"""End-to-end controls and localhost forwarding on the running Android app."""
import http.client
import json
import re
import time
from urllib.parse import urlsplit


def complete(env):
    click, find, ui, text, adb, shell, screenshot, out = (env[k] for k in
        ('click','find','ui','text','adb','shell','screenshot','out'))
    evidence = {}

    def log(key, result):
        evidence[key] = result
        (out/'interactions.json').write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding='utf-8')
        print(key, result, flush=True)

    def read(number):
        return adb('exec-out','run-as',env['pkg'],'cat',f"files/notes/{env['book']}/pages/{number:03}.sgp",binary=True)

    def exchange():
        click('傳到電腦')
        url = code = None
        for _ in range(4):
            strings = list(map(text, ui()))
            url = next((s for s in strings if s.startswith('http://')), None)
            code = next((s for s in strings if re.fullmatch('[0-9]{6}',s)),None)
            if url and code: break
        assert url and code, 'Pairing address unavailable'
        port = int(adb('forward','tcp:0',f'tcp:{urlsplit(url).port}'))
        def request(method, path, data=None, headers=None):
            with_conn = http.client.HTTPConnection('127.0.0.1',port,timeout=12)
            try:
                with_conn.request(method,path,data,headers or {})
                response = with_conn.getresponse()
                raw = response.read()
                assert 200 <= response.status < 300, (path,response.status,raw[:100])
                return raw
            finally:
                with_conn.close()
        try:
            assert b'<html' in request('GET','/').lower()
            raw = request('POST','/api/pair',json.dumps({'code':code}),{'Content-Type':'application/json'})
            auth = {'Authorization':'Bearer '+json.loads(raw)['token']}
            before = read(1)
            start = time.monotonic()
            request('POST','/api/upload',b'SGline roundtrip',dict(auth,**{'Content-Type':'text/plain'}))
            elapsed = round(time.monotonic() - start, 3)
            after = read(1)
            assert len(after) > len(before) and after.startswith(before)
            checks = {'md':b'SGline roundtrip','tex':b'\\frac','png':b'\x89PNG','pdf':b'%PDF'}
            sizes = {}
            for fmt,marker in checks.items():
                file = request('GET','/api/download?type='+fmt,headers=auth)
                assert marker in file,fmt
                (out/('received.'+fmt)).write_bytes(file)
                sizes[fmt] = len(file)
            request('DELETE','/api/pair',headers=auth)
            log('paired upload and download',dict(seconds=elapsed,bytes=sizes))
        finally:
            adb('forward','--remove',f'tcp:{port}')
            click('關閉')
        screenshot('after-transfer')

    def courses():
        click('側欄'); click('課程與主題'); time.sleep(.8)
        nodes = ui(); print('courses',list(filter(None,map(text,nodes)))[:33])
        screenshot('courses')
        count = next((text(n) for n in nodes if '格裡碰過' in text(n)), '')
        assert re.fullmatch(r'10 格裡碰過 \d+ 格', count), count
        log('course grid', count)
        click('看原筆跡', '主題', nodes=nodes)
        time.sleep(.6)
        nodes = ui(); print('topic',list(filter(None,map(text,nodes)))[:31]); screenshot('topic')
        for _ in range(4):
            if any(text(n) == '寫過' for n in nodes): break
            shell('input','swipe',650,1420,650,480,320); nodes = ui()
        click('寫過',nodes=nodes); time.sleep(.7); screenshot('record')
        shell('input','keyevent','BACK'); find('A4 書寫區')
        click('側欄'); click('AI 記得的'); time.sleep(.65); screenshot('memory')
        labels = list(filter(None,map(text,ui())))
        assert 'AI 記得的' in labels and '改' in labels and '刪除' in labels, labels[:25]
        assert any('未命名，第 1 頁' in label for label in labels), labels[:15]
        assert not any(env['book'] in label for label in labels), 'Internal book ID shown to user'
        log('memory', labels)
        shell('input','keyevent','BACK'); find('A4 書寫區')

    def widgets():
        click('新增一頁','下一頁'); find('A4 書寫區')
        click('新增一頁'); find('A4 書寫區')
        for index,(kind,label) in enumerate([('choice','選擇題'),('fill','填空題'),('steps','分步提示'),('plot','函數圖'),('figure','幾何圖'),('mindmap','思維導圖'),('component','自製元件')]):
            if index:
                click('新增一頁'); find('A4 書寫區')
            click('插入'); click(label); time.sleep(.9)
            current = read(index+3)
            assert kind.encode() in current, (kind,len(current))
            (out/f'{kind}.sgp').write_bytes(current)
            screenshot(kind)
            log(kind, len(current))
            if index == 0:
                # The sample question is above a vertical list. Verify a real answer transaction.
                for y in (675,710,742,785,820):
                    shell('input','tap',250,y); time.sleep(.5)
                    new = read(3)
                    if b'answer' in new[len(current):] and b'selected' in new[len(current):]:
                        (out/'answered-choice.sgp').write_bytes(new)
                        screenshot('answered-choice'); log('choice answer',len(new)); break
                    current=new
                else: raise AssertionError('no answer event')
        click('側欄'); click('整理成一頁'); time.sleep(1.4)
        find('A4 書寫區'); screenshot('organized')
        organized = read(10)
        assert b'organize' in organized
        (out/'organized.sgp').write_bytes(organized)
        log('organized',len(organized))

    failures = []
    for flow in [exchange, courses, widgets]:
        try: flow()
        except Exception as e:
            screenshot('failed-'+flow.__name__)
            failures.append((flow.__name__,str(e)[:400]))
            print('failed',failures[-1])
            for _ in range(3):
                if any(n['class'].endswith('ViewFactoryHolder') for n in ui()): break
                shell('input','keyevent','BACK'); time.sleep(.65)
    assert not failures,failures
