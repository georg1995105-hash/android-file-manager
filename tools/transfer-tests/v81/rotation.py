"""Decode every captured TV video frame during a natural rotation; no QR is retained as evidence."""
import hashlib,os,signal,subprocess as sp,time
from PIL import Image
from pyzbar.pyzbar import decode,ZBarSymbol
from screens import *
def native(code):return re.fullmatch(rb'http://[^/]+/?#pfm2=\d+\.[0-9A-Fa-f]{64}\.[A-Za-z0-9_-]+\.[0-9a-f]{64}',code) is not None
def sample():
 device(TV);enter();first=qr()
 rect=first[2];w,h=rect[2]-rect[0],rect[3]-rect[1];remote='/sdcard/fa81-rotation.mp4';local=D/'private-rotation.mp4'
 proc=sp.Popen(['adb','-s',TV,'shell','screenrecord','--bit-rate','10000000','--time-limit','155',remote],stdout=sp.DEVNULL,stderr=sp.DEVNULL)
 try:
  time.sleep(2);set_frame();time.sleep(1)
 finally:
  sp.run(['adb','-s',TV,'shell','pkill','-INT','screenrecord'],capture_output=True,timeout=10)
  proc.wait(timeout=15)
 call('pull',remote,local);v.shell('rm','-f',remote)
 (D/'rotation-index.json').write_text(json.dumps({'rect':rect,'old':hashlib.sha256(first[1]).hexdigest()}))
def verify():
 local=D/'private-rotation.mp4';idx=json.loads((D/'rotation-index.json').read_text());rect=idx['rect'];w,h=rect[2]-rect[0],rect[3]-rect[1]
 cli=['ffmpeg','-nostdin','-v','error','-i',str(local),'-vf',f'crop={w}:{h}:{rect[0]}:{rect[1]}','-vsync','0','-pix_fmt','gray','-f','rawvideo','-']
 # crop filter rounds odd sizes/positions on YUV inputs. Convert before crop.
 cli[cli.index('-vf')+1]=f'format=gray,crop={w}:{h}:{rect[0]}:{rect[1]}'
 codes=set();frames=0;bad=0;last_image=None;last_value=None;transitions=0;previous=None
 with sp.Popen(cli,stdout=sp.PIPE) as dec:
  while True:
   data=dec.stdout.read(w*h)
   if not data:break
   assert len(data)==w*h
   sha=hashlib.sha256(data).digest()
   if sha!=last_image:
    vals=decode(Image.frombytes('L',(w,h),data),symbols=[ZBarSymbol.QRCODE])
    last_image=sha;last_value=vals[0].data if len(vals)==1 and native(vals[0].data) else None
   if last_value is None:bad+=1
   else:
    codes.add(last_value)
    if previous is not None and last_value!=previous:transitions+=1
    previous=last_value
   frames+=1
  assert dec.wait(timeout=8)==0
 local.unlink()
 report('qr-frame-observation',capturedFrames=frames,failedToDecode=bad,distinct=len(codes),observedTransitions=transitions)
 assert frames>=2 and bad==0 and any(hashlib.sha256(q).hexdigest()==idx['old'] for q in codes) and len(codes)>=2 and transitions>=1,'QR disappeared, was unreadable, or rotation not captured'
