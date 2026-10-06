import pathlib, struct, json
import numpy as np
p=pathlib.Path(__file__).with_name('2026-10-03-distorted-obs-audio.wav')
b=p.read_bytes(); pos=12
while pos+8<=len(b):
    tag=b[pos:pos+4]; n=struct.unpack_from('<I', b,pos+4)[0]
    if tag==b'data':
        x=np.frombuffer(b,dtype='<f4',count=n//4,offset=pos+8).reshape(-1,2); break
    pos+=8+n+(n%2)
m=x.mean(axis=1); d=np.diff(m); sr=48000
phase=np.arange(len(d))%480
energy=np.bincount(phase,weights=d*d,minlength=480)/np.bincount(phase,minlength=480)
seconds=[]
for i in range(0,len(m),sr):
    y=m[i:i+sr]; dy=np.diff(y)
    spec=np.abs(np.fft.rfft(y*np.hanning(len(y))))**2
    freqs=np.fft.rfftfreq(len(y),1/sr)
    seconds.append(dict(second=i/sr,rms=float(np.sqrt(np.mean(y*y))),peak=float(np.max(np.abs(y))),
        derivative_peak=float(np.max(np.abs(dy))),above8k_fraction=float(spec[freqs>8000].sum()/max(spec.sum(),1e-30))))
out=dict(duration=len(m)/sr,peak=float(np.max(np.abs(x))),near_full_scale=int((np.abs(x)>=.999).sum()),
    channel_difference_peak=float(np.max(np.abs(x[:,0]-x[:,1]))),
    derivative_phase_peak_to_median=float(energy.max()/np.median(energy)),
    derivative_phase_peak_index=int(energy.argmax()),seconds=seconds)
target=p.with_suffix('.analysis.json'); target.write_text(json.dumps(out,indent=2))
print(json.dumps(out,indent=2))
