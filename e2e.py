import subprocess as sp, re, time, os, urllib.request
P='io.github.taskin26.baskonus'; os.makedirs('out',exist_ok=True); n=0
def adb(*a):
    try: return sp.run(['adb',*a],capture_output=True,text=True,timeout=60).stdout
    except sp.TimeoutExpired: print('adb zaman asimi',a[:3],flush=True); return ''
def dump():
    for _ in range(5):
        x=adb('exec-out','uiautomator','dump','/dev/tty')
        if '<hierarchy' in x: return re.sub(r'&#(\d+);',lambda m: chr(int(m.group(1))),x).replace('&apos;',"'").replace('&quot;','"')
        time.sleep(1)
    return ''
def anr():
    m=re.search(r'text="Wait"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',dump())
    if m: a=list(map(int,m.groups())); adb('shell','input','tap',str((a[0]+a[2])//2),str((a[1]+a[3])//2)); time.sleep(3)
def texts(): return [t for t in re.findall(r'text="([^"]+)"',dump())]
def shot(l):
    global n; n+=1
    open(f'out/{n:02d}-{l}.png','wb').write(sp.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)
    print(f'== {l}:',' | '.join(texts()),flush=True)
def find(t,last=False,tries=12):
    for _ in range(tries):
        m=re.findall(r'text="'+re.escape(t)+r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',dump())
        if m:
            a=list(map(int,m[-1 if last else 0])); return str((a[0]+a[2])//2),str((a[1]+a[3])//2)
        time.sleep(1)
    shot('BULUNAMADI'); raise SystemExit('BULUNAMADI '+t)
def tap(t,last=False): adb('shell','input','tap',*find(t,last)); time.sleep(1.5)
def typ(l,v): tap(l); adb('shell','input','text',v); time.sleep(.5); adb('shell','input','keyevent','111'); time.sleep(1)
def peer(c): r=urllib.request.urlopen('http://127.0.0.1:9000/'+c,timeout=20).read().decode().strip(); print('peer',c,r[:900],flush=True); return r
def scrollto(t):
    for _ in range(8):
        if t in texts(): return
        adb('shell','input','swipe','540','1800','540','700','400'); time.sleep(1)
def allow():
    for _ in range(3):
        tx=texts()
        for b in ('While using the app','Only this time','Allow'):
            if b in tx: tap(b); break
        else: return
def top(l):
    print('##',l,re.findall(r'topResumedActivity=.*?u0 (\S+)',adb('shell','dumpsys','activity','activities')),re.findall(r'mWakefulness=\w+',adb('shell','dumpsys','power')),flush=True)
def run():
    time.sleep(40); anr(); adb('shell','settings','put','global','hide_error_dialogs','1'); print(adb('install','app-test.apk')); adb('logcat','-c'); sp.Popen('adb logcat -v time > /tmp/logcat.txt 2>&1',shell=True,start_new_session=True); adb('emu','geo','fix','28.9784','41.0082')
    peer('reg'); peer('photo'); peer('bday'); peer('on'); inv=urllib.request.urlopen('http://127.0.0.1:9000/inv').read().decode().split('"')[3]
    adb('shell','am','start','-W','-a','android.intent.action.VIEW','-d','baskonus://davet/'+inv); time.sleep(4)
    typ('Telefon numaran','05550000001'); typ('Adın','Ali'); typ('Şifre (en az 8 karakter)','sifre1234'); tap('Kayıt ol'); time.sleep(4)
    allow(); time.sleep(3)
    adb('shell','appops','set',P,'SYSTEM_ALERT_WINDOW','allow'); adb('shell','dumpsys','deviceidle','whitelist','+'+P)
    tap('Gerek yok') if 'Gerek yok' in texts() else None
    time.sleep(3); shot('ana-ekran-dogumgunu-avatar')
    tap('Bora'); time.sleep(2)
    # Konum gönder
    tap('📍 Konumum'); allow(); time.sleep(8); peer('ev'); shot('konum-gonderildi')
    # Gelen konuşma ve konum
    peer('talk'); time.sleep(5); peer('loc'); time.sleep(3); shot('konum-geldi')
    # Bas-konuş (son konuşulan kaydedilsin)
    x,y=find('BAS KONUŞ'); sp.run(['adb','shell','input','swipe',x,y,x,y,'2500']); time.sleep(3); peer('ev'); peer('hist')
    tap('🕘 Son 24 saat'); time.sleep(4); shot('gecmis')
    tap('Dinle'); time.sleep(1); shot('gecmis-dinleniyor'); time.sleep(4); adb('shell','input','keyevent','4'); time.sleep(2)
    # Kulaklık düğmesi
    adb('shell','input','keyevent','4'); time.sleep(2); tap('Ayarlar'); scrollto('Kulaklık düğmesiyle konuş'); tap('Kulaklık düğmesiyle konuş'); time.sleep(1); shot('kulaklik-ayar')
    adb('shell','input','keyevent','3'); time.sleep(3); peer('ev')
    adb('shell','input','keyevent','79'); time.sleep(3); shot('kulaklik-konusuyor'); print('media',re.findall(r'(?:active=\w+|package=io\S+)',adb('shell','dumpsys','media_session'))[:6])
    adb('shell','input','keyevent','79'); time.sleep(2); print('kulaklik olaylar'); peer('ev'); peer('hist')
    adb('shell','am','start','-n',P+'/.MainActivity'); time.sleep(3); tap('Kaçırılan'); time.sleep(2); shot('kacirilan'); print('BASARILI')

def server(): sp.Popen('node index.js >>/tmp/srv.log 2>&1',shell=True,cwd='server',env={**os.environ,'INVITE_CODE':'kod12345','ADMIN_PHONE':'05550000002','PUBLIC_URL':'http://10.0.2.2:8080','APK_BASE_URL':'http://127.0.0.1:9','DATABASE_URL':'postgres://postgres:test@127.0.0.1/postgres'},start_new_session=True)
server(); time.sleep(3); sp.Popen('node peer.js >/tmp/peer.log 2>&1',shell=True,cwd='server',start_new_session=True); time.sleep(2)
try: run()
except BaseException as e: print('HATA',repr(e))
finally:
    print(sp.run('cat /tmp/peer.log; grep -E -A45 "FATAL EXCEPTION|Fatal signal|Abort message" /tmp/logcat.txt | head -150; grep -E "W/(SosAlarm|Locator|Photos|PttService)|has died|ActivityManager.*Kill" /tmp/logcat.txt | tail -20',shell=True,capture_output=True,text=True).stdout); sp.run('pkill -f "node index.js"; pkill -f "node peer.js"',shell=True)
