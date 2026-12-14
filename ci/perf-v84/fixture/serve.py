"""Run from the test workstation. Serves only generated test assets over loopback."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import base64, binascii, struct, zlib, hashlib, sys
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent

def chunk(tag, data):
    return struct.pack('!I',len(data))+tag+data+struct.pack('!I',binascii.crc32(tag+data)&0xffffffff)

def tile(index):
    w, h = 768, 432
    row = bytearray()
    for i in range(256):
        row.extend((i, (i+index*17)%256, ((i^index)*3)%256))
    raw=bytearray()
    block=bytes(row)*4
    for y in range(h):
        shift = 3*((y*(1+index)+y*y//33)%256)
        raw.append(0)
        raw.extend(block[shift:shift+w*3])
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('!IIBBBBB',w,h,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(raw,3))+chunk(b'IEND',b'')

assets={'/':('text/html; charset=utf-8', (ROOT/'index.html').read_bytes()),
        '/bench.js':('text/javascript; charset=utf-8',(ROOT/'bench.js').read_bytes()),
        '/probe.woff':('font/woff',base64.b64decode((ROOT/'digits.woff.b64').read_text()))}
for n in range(12): assets[f'/tile-{n}.png']=('image/png',tile(n))

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        path = urlsplit(self.path).path
        if path not in assets:
            self.send_error(404);return
        content_type, data=assets[path]
        self.send_response(200)
        self.send_header('Cache-Control','no-store' if path=='/' else 'public,max-age=1800')
        self.send_header('Content-Type',content_type)
        self.send_header('Content-Length',str(len(data)))
        self.end_headers(); self.wfile.write(data)

if __name__=='__main__':
    if '--check' in sys.argv:
        print('Fixture:',len(assets),'assets, SHA256',hashlib.sha256(b''.join(data for _,data in assets.values())).hexdigest())
    else:
        print('Run adb reverse tcp:18080 tcp:18080 and open http://127.0.0.1:18080/ on the test device.')
        ThreadingHTTPServer(('127.0.0.1',18080),Handler).serve_forever()
