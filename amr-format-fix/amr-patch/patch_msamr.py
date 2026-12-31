"""Teaches Linphone's AMR plugin the bandwidth-efficient layout. Usage: patch_msamr.py <msamr dir>"""
import re
import shutil
import sys
from pathlib import Path

root = Path(sys.argv[1])
shutil.copy(Path(__file__).with_name("amr_be.h"), root / "src" / "amr_be.h")


def sub(name, old, new):
    path = root / "src" / name
    text = path.read_text()
    if text.count(old) != 1:
        sys.exit(f"patch_msamr: expected one match in {name}: {old!r} (found {text.count(old)})")
    path.write_text(text.replace(old, new))


# Accept the codec whichever layout the other side uses.
sub("msamr.c", """	PayloadType *candidate=NULL;
""", """	PayloadType *candidate=NULL;
	PayloadType *fallback=NULL;
	int remote_aligned=0;
""")
sub("msamr.c", """			if (octedalign1==octedalign2) {""", """			remote_aligned=octedalign2;
			if (fallback==NULL) fallback=pt;
			if (octedalign1==octedalign2) {""")
sub("msamr.c", """	return candidate ? payload_type_clone(candidate) : NULL;
""", """	if (candidate) return payload_type_clone(candidate);
	if (fallback==NULL) return NULL;
	candidate=payload_type_clone(fallback);
	/* Answering an offer: state the layout that was offered */
	if (!reading_response) payload_type_set_recv_fmtp(candidate, remote_aligned ? "octet-align=1" : "mode-change-capability=2");
	return candidate;
""")

FMTP = """static int enc_add_fmtp(MSFilter *obj, void *arg) {"""
for name, bits, max_mode in (("amrnb.c", "amr_nb_bits", 7), ("amrwb.c", "amr_wb_bits", 8)):
    path = root / "src" / name
    text = path.read_text()
    text = text.replace("typedef struct EncState {", '#include "amr_be.h"\n\ntypedef struct EncState {', 1) \
        if name == "amrwb.c" else text.replace("#define OUT_MAX_SIZE 32\n", '#define OUT_MAX_SIZE 32\n\n#include "amr_be.h"\n', 1)
    path.write_text(text)
    sub(name, "typedef struct EncState {", "typedef struct EncState {\n\tint octet_aligned;")

    # Encoder: repack unless octet-align=1 was negotiated.
    sub(name, "		*tocs &= 0x7F; // last payload\n", f"""		*tocs &= 0x7F; // last payload
		if (!s->octet_aligned) {{
			uint8_t packed[1024];
			int oa_len = (int)(om->b_wptr - om->b_rptr);
			if (oa_len <= (int)sizeof(packed)) {{
				int be_len = amr_oa_to_be(om->b_rptr, oa_len, packed, {bits});
				memcpy(om->b_rptr, packed, be_len);
				om->b_wptr = om->b_rptr + be_len;
			}}
		}}
""")
    # Read the negotiated layout and the allowed bitrates.
    text = path.read_text()
    start = text.index(FMTP)
    brace = text.index("\n\n", text.index("EncState *s", start))
    added = f"""
	{{
		char value[64] = {{0}};
		if (fmtp_get_value(fmtp, "octet-align", value, sizeof(value))) s->octet_aligned = atoi(value);
		memset(value, 0, sizeof(value));
		if (fmtp_get_value(fmtp, "mode-set", value, sizeof(value) - 1)) {{
			int best = -1;
			char *p = value;
			while (*p) {{
				if (*p >= '0' && *p <= '9') {{
					int mode = (int)strtol(p, &p, 10);
					if (mode <= {max_mode} && mode > best) best = mode;
				}} else ++p;
			}}
			if (best >= 0) s->mode = best;
		}}
	}}"""
    path.write_text(text[:brace] + added + text[brace:])

# The wideband state is not zeroed when created.
sub("amrwb.c", "	s->dtx = 0;\n", "	s->dtx = 0;\n	s->octet_aligned = 0;\n")

# Decoders: convert incoming bandwidth-efficient packets first.
for name, bits in (("amrnb.c", "amr_nb_bits"), ("amrwb.c", "amr_wb_bits")):
    path = root / "src" / name
    text = path.read_text()
    pattern = re.compile(r"\n([ \t]*)(/\*[^\n]*CMR[^\n]*\*/\n[ \t]*)?im->b_rptr\s*(\+\+|\+= *1);")
    match = pattern.search(text)
    if not match:
        sys.exit(f"patch_msamr: decoder header skip not found in {name}")
    ind = match.group(1)
    # narrowband decodes inside a loop; wideband inside a function called per packet
    leave = "continue" if name == "amrnb.c" else "return"
    convert = f"""
{ind}msgpullup(im, -1);
{ind}if (!amr_is_octet_aligned(im->b_rptr, (int)(im->b_wptr - im->b_rptr), {bits})) {{
{ind}	mblk_t *aligned = allocb(2048, 0);
{ind}	int out_len = amr_be_to_oa(im->b_rptr, (int)(im->b_wptr - im->b_rptr), aligned->b_wptr, 2048, {bits});
{ind}	if (out_len < 0) {{
{ind}		ms_warning("Bad AMR packet");
{ind}		freemsg(aligned);
{ind}		freemsg(im);
{ind}		{leave};
{ind}	}}
{ind}	aligned->b_wptr += out_len;
{ind}	mblk_meta_copy(im, aligned);
{ind}	freemsg(im);
{ind}	im = aligned;
{ind}	sz = out_len;
{ind}}}
"""
    text = text[:match.start()] + convert + text[match.start():]
    # the include must come before the decoder too
    text = text.replace('#include "amr_be.h"\n', "", 1)
    first = text.index("\n#ifdef _MSC_VER\n#include <stdint.h>")
    text = text[:first] + '\n#include "amr_be.h"\n' + text[first:]
    path.write_text(text)
print("msamr patched")
