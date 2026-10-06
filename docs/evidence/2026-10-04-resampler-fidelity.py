"""Offline model of current AudioSession block conversion; not device evidence."""
import json, pathlib
import numpy as np
sr=48000; count=400; frequency=1000
t=np.arange((count+1)*480)/sr
samples=np.round(np.sin(2*np.pi*frequency*t)*16000).astype(np.int16)
results=[]
for jitter in (0,10,100,500):
    # Alternating timestamp error cancels over pairs; PCM is a clean stable tone.
    timestamps=np.arange(count+1)*10000 + np.where(np.arange(count+1)%2, jitter, 0)
    fraction=0.; output=[]
    for block,delta in enumerate(np.diff(timestamps)):
        duration=delta*sr/1e6+fraction; frames=int(np.floor(duration)); fraction=duration-frames
        position=np.arange(frames)*480/frames
        a=np.minimum(position.astype(int),479); blend=position-a
        base=block*480
        output.append((samples[base+a]*(1-blend)+samples[base+a+1]*blend)/32768)
    y=np.concatenate(output); n=len(y)
    basis=np.column_stack([np.sin(2*np.pi*frequency*np.arange(n)/sr),np.cos(2*np.pi*frequency*np.arange(n)/sr)])
    fitted=basis@np.linalg.lstsq(basis,y,rcond=None)[0]
    residual=np.sqrt(np.mean((y-fitted)**2)); fundamental=np.sqrt(np.mean(fitted**2))
    results.append(dict(timestamp_error_us=jitter,output_frames=n,
        tone_residual_db=float(20*np.log10(max(residual,1e-15)/fundamental))))
p=pathlib.Path(__file__).with_suffix('.json'); p.write_text(json.dumps(results,indent=2)); print(p.read_text())
