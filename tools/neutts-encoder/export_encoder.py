"""
Turns the encoder half of neuphonic/distill-neucodec (Apache-2.0) into one int8 ONNX file for
the phone: "audio" float [1,1,133120] at 16 kHz in, "codes" int32 [1,1,416] out.

  python export_encoder.py OUT.onnx [clip.wav ...]     clips: 16 kHz mono, up to 8.3 s, to compare

Accept the terms on the model's Hugging Face page and run `hf auth login` first. Tested with
torch 2.6.0, neucodec 0.0.6, onnx 1.24.0, onnxscript 0.3.2, onnxruntime 1.32.
"""
import os, sys, tempfile
import torch, numpy as np, soundfile as sf, onnx, onnx.inliner, onnxruntime as ort
from neucodec import DistillNeuCodec
torch.set_num_threads(4)
m=DistillNeuCodec.from_pretrained("neuphonic/distill-neucodec").eval()
class E(torch.nn.Module):
    def __init__(s): super().__init__(); s.m=m
    def forward(s,y):                         # [1,1,T], T a multiple of 320
        a=s.m.fc_sq_prior(s.m.codec_encoder(y)).transpose(1,2)
        h=s.m.semantic_model(torch.nn.functional.pad(y[:,0],(160,160))).last_hidden_state.transpose(1,2)
        h=s.m.SemanticEncoder_module(h)
        n=torch.minimum(torch.tensor(a.shape[-1]),torch.tensor(h.shape[-1])) if torch.jit.is_tracing() else min(a.shape[-1],h.shape[-1])
        x=torch.cat([h[:,:,:n],a[:,:,:n]],1)
        x=s.m.fc_prior(x.transpose(1,2)).transpose(1,2)
        return s.m.generator(x,vq=True)[1].to(torch.int32)
e=E().eval()
from torch.nn.utils import parametrize
for q in m.modules():
    if parametrize.is_parametrized(q):
        for k in list(q.parametrizations): parametrize.remove_parametrizations(q,k)
import local_attention.local_attention as la
def pad_to_multiple(t,multiple,dim=-1,value=0):
    n=int(t.shape[dim]); r=-n%int(multiple)
    if r==0: return False,t
    return True,torch.nn.functional.pad(t,(*((0,)*(-1-dim)*2),0,r),value=value)
la.pad_to_multiple=pad_to_multiple
def look_around(x,backward=1,forward=0,pad_value=-1,dim=2):
    n=int(x.shape[1]); edge=torch.full_like(x[:,:1],pad_value)
    p=torch.cat([edge]*backward+[x]+[edge]*forward,1)
    return torch.cat([p[:,k:k+n] for k in range(backward+forward+1)],dim)
_old=la.look_around
for shape in ((2,5,7),(3,4,6,8)):
    q=torch.randn(shape); assert torch.equal(_old(q,1,0),look_around(q,1,0)) and torch.equal(_old(q,1,1),look_around(q,1,1))
la.look_around=look_around
T=416*320   # 8.32 s: the longest clip the app uses, shorter ones are followed by silence
def fixed(f):
    y,rate=sf.read(f,dtype="float32"); assert rate==16000 and y.ndim==1 and len(y)<=T, f
    return len(y)//320,np.pad(y,(0,T-len(y)))[None,None]
def digits(c): return np.stack([(c>>(2*i))&3 for i in range(8)])

import onnxscript._framework_apis.torch_2_6 as api
from onnxruntime.quantization import quantize_dynamic, QuantType
api.convert_version=lambda model,target: model   # the graph is opset 18 already, converting it fails
out,clips=sys.argv[1],sys.argv[2:]
with torch.no_grad(), tempfile.TemporaryDirectory() as tmp:
    raw,flat=os.path.join(tmp,"raw.onnx"),os.path.join(tmp,"flat.onnx")
    torch.onnx.export(e,(torch.randn(1,1,T)*.05,),input_names=["audio"],output_names=["codes"],dynamo=True,opset_version=18).save(raw)
    # Flatten first: the shrinking step only sees weights that are direct inputs.
    onnx.save(onnx.inliner.inline_local_functions(onnx.load(raw)),raw)
    o=ort.SessionOptions(); o.log_severity_level=3
    o.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_BASIC; o.optimized_model_filepath=flat
    ort.InferenceSession(raw,o)
    quantize_dynamic(flat,out,weight_type=QuantType.QInt8,op_types_to_quantize=["MatMul","Gemm"],per_channel=True)
    s=ort.InferenceSession(out)
    for f in clips:
        n,y=fixed(f); a=e(torch.from_numpy(y)).numpy().ravel()[:n]; b=s.run(None,{"audio":y})[0].ravel()[:n]
        print(f,"same codes",round(float((a==b).mean()),2),"same digits",round(float((digits(a)==digits(b)).mean()),2))
print(out,os.path.getsize(out))
