import sys,subprocess,re,os
sys.path.insert(0,'C:/Users/famil/AppData/Local/Temp/claude/s/077682584245/scratchpad')
import stages
from stages import show,cut,meth
F='ingame-menu-030'; D='upstream/dev'; J='app/src/main/java/dev/peanuts/'
def r(p): return open(p,encoding='utf-8').read()
def w(p,s):
    os.makedirs(os.path.dirname(p) or '.',exist_ok=True); open(p,'w',encoding='utf-8',newline='\n').write(s)
def take(*ps,c=F):
    for p in ps: w(p,show(c,p))
def sub(s,a,b,n=1):
    assert s.count(a)==n,(s.count(a),a[:120]); return s.replace(a,b)
def git(*a): 
    x=subprocess.run(['git',*a],capture_output=True,text=True,encoding='utf-8'); assert x.returncode==0,(a,x.stdout,x.stderr); return x.stdout
def commit(msg,*ps):
    git('add','-A',*ps) if ps else git('add','-A')
    if git('diff','--cached','--name-only').strip(): git('commit','-qm',msg)
def icons(*names):
    s=r('scripts/icons.py'); f=show(F,'scripts/icons.py')
    for n in names:
        i=f.index(f'    "{n}":'); j=f.index('\n    "',i+5)+1; k=f.index('\n    #',i+5)+1 if '\n    #' in f[i+5:] else j; e=min(j,k); blk=f[i:e]
        a='    "list": [("s", "M10 6.5H20'; s=sub(s,a,blk+a); take(f'app/src/main/res/drawable/pi_{n}.xml')
    w('scripts/icons.py',s)
def panel(k):
    """InGamePanel at stage k"""
    s=show(F,J+'app/InGamePanel.java'); d=show(D,J+'app/InGamePanel.java')
    if k<4: s=s.replace(cut(s,'        dev.peanuts.ingame.Pop.picture = to','\n',True),'')
    if k<12:   # the game menu's Arrange screens row, as on dev
        a=cut(s,'        }\n        // Arrange screens, in every game','        rows.add(arrangeRow);\n',True); b=cut(d,'            // Arrange screens, where the game','            rows.add(arrangeRow);\n        }\n',True)
        s=sub(s,a,b)
    if k<6:   # the ways between tabs are the Peanuts tab's
        s=s.replace(cut(s,"    /** The open quick menu's tab of this name","    /** The menu's foot:"),'')
    if k<5:
        s=sub(s,'''        if (p == bottomPanel) bottomSheet(p, p.getChildAt(1));
        dev.peanuts.ui.PanelPolish.apply(box);''','''        if (p == bottomPanel) bottomSheet(p, p.getChildAt(1));
        View map = box.findViewById(5300);   // SidePanel.ID_MAP: Button mapping is the game menu's
        if (map != null && map.getParent() == box) {
            int i = box.indexOfChild(map);
            box.removeViewAt(i);
            View before = i > 0 ? box.getChildAt(i - 1) : null;   // "Next start" with nothing under it
            if (before instanceof TextView && "Next start".contentEquals(((TextView) before).getText()) && i - 1 == box.getChildCount() - 1) box.removeViewAt(i - 1);
        }
        dev.peanuts.ui.PanelPolish.apply(box);''')
    return s
def pop(usb=False,bare=False):
    s=show(F,J+'ingame/Pop.java')
    if not usb:
        s=s.replace(cut(s,'    private static java.lang.ref.WeakReference<android.app.Dialog> up;',"    /** The menus' focus frame on"),'')
        s=s.replace('        up = new java.lang.ref.WeakReference<>(d);\n','')
    if not bare: s=s.replace(cut(s,'    /** What stands alone in the middle of the dimmed game','    private static void window('),'')
    return s
