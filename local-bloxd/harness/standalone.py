"""Create a single offline HTML file with the module's actual renderer, assets and local engine."""
from pathlib import Path
import base64, json, re, sys

assets=Path(__file__).resolve().parents[1]/'src/main/assets/bloxd'
folder=assets/'local26'
def embed(path,kind):
    return 'data:'+kind+';base64,'+base64.b64encode(path.read_bytes()).decode()

def make():
    html=(folder/'home.html').read_text(encoding='utf8')
    files=['art.json','../bloxd_world_meta.json','../bloxd_protocol_map.json']
    pack={key:json.loads((folder/key).read_text(encoding='utf8')) for key in files}
    pack['tiles.png']=embed(folder/'tiles.png','image/png')
    for key in pack['art.json']['modes']:
        pack[key+'.jpg']=embed(folder/(key+'.jpg'),'image/jpeg')
    payload=json.dumps(pack,separators=(',',':'),ensure_ascii=True,allow_nan=False).replace('<','\\x3c')
    chunk=(assets/'static/js/7rp1w.156.69c43f4d.chunk.js').read_text(encoding='utf8')
    assert chunk.count('export const ')==3 and 'import.meta' not in chunk
    rt=chunk.replace('export const ','const ')
    init='window.Local26={pack:'+payload+'};\nLocal26.embeddedRuntime=(()=>{'+rt+'\nreturn {id,ids,modules};})();'
    assert '</script' not in init.lower()
    html=html.replace('window.Local26={};',init).replace('href="/index.html"','hidden')
    css=(folder/'style.css').read_text().replace('../static/rubik-variable.woff2',embed(assets/'static/rubik-variable.woff2','font/woff2'))
    html=html.replace('<link rel="stylesheet" href="style.css">','<style>'+css+'</style>')
    def script(match):
        s=(folder/match.group(1)).read_text(encoding='utf8');assert '</script' not in s.lower()
        return '<script>\n'+s+'\n</script>'
    html=re.sub(r'<script src="([^"]+)"></script>',script,html)
    assert '<script src=' not in html
    return html.replace("connect-src 'self'", "connect-src 'none'")
if __name__=='__main__':
    Path(sys.argv[1]).write_text(make(),encoding='utf8')
