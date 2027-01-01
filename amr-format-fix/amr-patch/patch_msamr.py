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
				if (be_len < 0) {{
					ms_warning("Could not pack AMR encoder payload");
					freemsg(om);
					continue;
				}}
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

# The narrowband decoder originally stores only the codec handle in f->data.
sub("amrnb.c", """static void dec_init(MSFilter *f) {
	f->data = Decoder_Interface_init();
}""", """typedef struct DecState {
	void *codec;
	int octet_aligned;
} DecState;

static void dec_init(MSFilter *f) {
	DecState *s = ms_new0(DecState, 1);
	s->codec = Decoder_Interface_init();
	f->data = s;
}""")
sub("amrnb.c", "Decoder_Interface_Decode(f->data,", "Decoder_Interface_Decode(((DecState *)f->data)->codec,")
sub("amrnb.c", "Decoder_Interface_exit(f->data);", """DecState *s = (DecState *)f->data;
	Decoder_Interface_exit(s->codec);
	ms_free(s);""")
sub("amrwb.c", "typedef struct DecState {", "typedef struct DecState {\n\tint octet_aligned;")
sub("amrwb.c", "s->state = D_IF_init();", "s->octet_aligned = 0;\n\ts->state = D_IF_init();")
# AMR-WB frame type 9 carries comfort noise (SID).
sub("amrwb.c", "if (index >= 9) {", "if (index > 9) {")

for name, bits, rate in (("amrnb.c", "amr_nb_bits", 8000), ("amrwb.c", "amr_wb_bits", 16000)):
    getters = f"""
static int get_audio_rate(MSFilter *f, void *arg) {{
	(void)f;
	*(int *)arg = {rate};
	return 0;
}}

static int get_audio_channels(MSFilter *f, void *arg) {{
	(void)f;
	*(int *)arg = 1;
	return 0;
}}

static int dec_add_fmtp(MSFilter *f, void *arg) {{
	DecState *s = (DecState *)f->data;
	char value[16] = {{0}};
	s->octet_aligned = fmtp_get_value((const char *)arg, "octet-align", value, sizeof(value)) && atoi(value) == 1;
	return 0;
}}

"""
    audio_methods = """	{ MS_FILTER_GET_SAMPLE_RATE, get_audio_rate },
	{ MS_FILTER_GET_NCHANNELS, get_audio_channels },
"""
    decoder_methods = audio_methods + "	{ MS_FILTER_ADD_FMTP, dec_add_fmtp },\n"
    if name == "amrwb.c":
        sub(name, "static MSFilterMethod dec_methods[]= {\n",
            "static MSFilterMethod dec_methods[]= {\n" + decoder_methods)
        sub(name, "static void decode(MSFilter *obj", getters + "static void decode(MSFilter *obj")
        state = "s"
        leave = "return"
    else:
        sub(name, "static void dec_process(MSFilter *f)", getters + "static void dec_process(MSFilter *f)")
        sub(name, "#ifdef _MSC_VER\n\nMSFilterDesc amrnb_dec_desc", "static MSFilterMethod dec_methods[] = {\n" +
            decoder_methods + "\t{ 0, NULL }\n};\n\n#ifdef _MSC_VER\n\nMSFilterDesc amrnb_dec_desc")
        sub(name, "\tdec_uninit,\n\tNULL,", "\tdec_uninit,\n\tdec_methods,")
        sub(name, "\t.uninit = dec_uninit\n", "\t.uninit = dec_uninit,\n\t.methods = dec_methods\n")
        state = "((DecState *)f->data)"
        leave = "continue"
    # Wideband places its encoder before the decoder definitions.
    if name == "amrwb.c":
        sub(name, "static MSFilterMethod enc_methods[] = {", """static int get_audio_rate(MSFilter *f, void *arg);
static int get_audio_channels(MSFilter *f, void *arg);

static MSFilterMethod enc_methods[] = {""")
    sub(name, "static MSFilterMethod enc_methods[] = {\n",
        "static MSFilterMethod enc_methods[] = {\n" + audio_methods)

    # Use the negotiated receive layout first. Accept the alternative only when
    # the preferred parse fails and the packet validates in the other layout.
    path = root / "src" / name
    text = path.read_text()
    pattern = re.compile(r"\n([ \t]*)(/\*[^\n]*CMR[^\n]*\*/\n[ \t]*)?im->b_rptr\s*(\+\+|\+= *1);")
    match = pattern.search(text)
    if not match:
        sys.exit(f"patch_msamr: decoder header skip not found in {name}")
    ind = match.group(1)
    convert = f"""
{ind}msgpullup(im, -1);
{ind}sz = (int)(im->b_wptr - im->b_rptr);
{ind}int valid_oa = amr_is_octet_aligned(im->b_rptr, sz, {bits});
{ind}if (!{state}->octet_aligned || !valid_oa) {{
{ind}	mblk_t *aligned = allocb(2048, 0);
{ind}	int out_len = amr_be_to_oa(im->b_rptr, sz, aligned->b_wptr, 2048, {bits});
{ind}	if (out_len >= 0) {{
{ind}		aligned->b_wptr += out_len;
{ind}		mblk_meta_copy(im, aligned);
{ind}		freemsg(im);
{ind}		im = aligned;
{ind}		sz = out_len;
{ind}	}} else {{
{ind}		freemsg(aligned);
{ind}		if (!valid_oa) {{
{ind}			ms_warning("Bad AMR packet");
{ind}			freemsg(im);
{ind}			{leave};
{ind}		}}
{ind}	}}
{ind}}}
"""
    text = text[:match.start()] + convert + text[match.start():]
    text = text.replace('#include "amr_be.h"\n', "", 1)
    first = text.index("\n#ifdef _MSC_VER\n#include <stdint.h>")
    text = text[:first] + '\n#include "amr_be.h"\n' + text[first:]
    path.write_text(text)
print("msamr patched")
