"""
Export your Applio/RVC model to ONNX for the Android app.

Run this on a PC or Google Colab INSIDE the Applio folder (it imports Applio's code).
Do not run it in Termux: PyTorch there is painful.

Usage:
    python export_onnx.py my-project_200e_15000s.pth out_dir

Produces in out_dir:
    voice.onnx       RVC generator   (inputs: phone, phone_lengths, pitch, pitchf, ds -> audio)
    contentvec.onnx  ContentVec      (input: audio [1, samples] 16 kHz -> feats [1, T, 768])
    meta.txt         sample rate and feature size

NOTE: written against Applio's layout from memory and NOT run. If an import path
differs in your Applio version, fix the two imports marked (A) and (B).
"""
import sys
from pathlib import Path

import torch

pth = sys.argv[1]
out = Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)

# ---------------------------------------------------------------- RVC generator
from rvc.lib.algorithm.synthesizers import Synthesizer  # (A)

cpt = torch.load(pth, map_location="cpu", weights_only=True)
tgt_sr = cpt["config"][-1]
cpt["config"][-3] = cpt["weight"]["emb_g.weight"].shape[0]
use_f0 = cpt.get("f0", 1)
version = cpt.get("version", "v1")
hidden = 768 if version == "v2" else 256
vocoder = cpt.get("vocoder", "HiFi-GAN")
assert use_f0, "This exporter expects a model trained with pitch (f0)."

net_g = Synthesizer(
    *cpt["config"], use_f0=use_f0, text_enc_hidden_dim=hidden, vocoder=vocoder
)
if hasattr(net_g, "enc_q"):
    del net_g.enc_q
net_g.load_state_dict(cpt["weight"], strict=False)
net_g.eval()


class SynthWrap(torch.nn.Module):
    def __init__(self, g):
        super().__init__()
        self.g = g

    def forward(self, phone, phone_lengths, pitch, pitchf, ds):
        audio = self.g.infer(phone, phone_lengths, pitch, pitchf, ds)[0]
        return audio  # [1, 1, samples]


T = 200
dummy = (
    torch.rand(1, T, hidden),
    torch.tensor([T]).long(),
    torch.randint(5, 255, (1, T)).long(),
    torch.rand(1, T) * 300 + 80,
    torch.LongTensor([0]),
)
torch.onnx.export(
    SynthWrap(net_g),
    dummy,
    str(out / "voice.onnx"),
    input_names=["phone", "phone_lengths", "pitch", "pitchf", "ds"],
    output_names=["audio"],
    dynamic_axes={"phone": {1: "T"}, "pitch": {1: "T"}, "pitchf": {1: "T"}, "audio": {2: "S"}},
    opset_version=17,
)
print("voice.onnx done, sample rate", tgt_sr, "feature size", hidden)

# ---------------------------------------------------------------- ContentVec
from transformers import HubertModel  # (B)

# Applio keeps ContentVec here after the first run / download:
cv_path = "rvc/models/embedders/contentvec"
hubert = HubertModel.from_pretrained(cv_path).eval()


class CVWrap(torch.nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, audio):
        # v2 models use the last hidden state (no final_proj)
        return self.m(audio)["last_hidden_state"]


torch.onnx.export(
    CVWrap(hubert),
    (torch.randn(1, 16000 * 3),),
    str(out / "contentvec.onnx"),
    input_names=["audio"],
    output_names=["feats"],
    dynamic_axes={"audio": {1: "N"}, "feats": {1: "T"}},
    opset_version=17,
)
print("contentvec.onnx done")

# ---------------------------------------------------------------- optional shrink
try:
    from onnxruntime.quantization import QuantType, quantize_dynamic

    quantize_dynamic(
        str(out / "contentvec.onnx"),
        str(out / "contentvec_int8.onnx"),
        weight_type=QuantType.QUInt8,
    )
    print("contentvec_int8.onnx done (smaller and faster; check the voice still sounds right)")
except Exception as e:  # noqa
    print("skip quantization:", e)

(out / "meta.txt").write_text(f"sample_rate={tgt_sr}\nfeature_size={hidden}\n")
