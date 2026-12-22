"""stage_sidepanel(k): SidePanel.java with the tabs of the stages up to k in the new look, the others as on dev. 2 General, 3 Performance, 4 Display, 5 Controls (all)"""
import re, subprocess
P='app/src/main/java/dev/peanuts/app/SidePanel.java'
def show(c,p): 
    r=subprocess.run(['git','show',f'{c}:{p}'],capture_output=True); assert r.returncode==0,(c,p); return r.stdout.decode('utf-8')
def cut(s,a,b,inc=False):
    i=s.index(a); j=s.index(b,i+1); return s[i:j+(len(b) if inc else 0)]
def meth(s,sig):   # a method with the comment over it
    i=s.index(sig); st=s.rindex('\n    }\n',0,i)+7; e=s.index('\n    }\n',i)+7
    return s[st:e].lstrip('\n')
def stage(k, final='ingame-menu-030', dev='upstream/dev'):
    n,o=show(final,P),show(dev,P)
    if k>=5: return n
    old=lambda sig: '\n'+meth(o,sig)
    body=cut(o,'        // Console mode (Docked / Handheld) while the game runs','\n    }\n\n    /** Display: the picture')
    perf='    /** Performance: the frame rate cap, the Upscaler, the dynamic resolution and frame generation */\n    private void performance() {\n'+body+'\n    }\n'
    disp=old('    private void display() {'); ctl=old('    private void controls() {'); nxt=old('    private void nextStartRows() {')
    parts=[]
    if k==2: parts+=['    // ---- Performance\n\n'+perf, old('    private void optionGroupRows() {'), old('    private void resolutionRow() {')]
    else:
        parts+=[cut(n,'    // ---- Performance: how it runs now','    // ---- Display: the overlay')]
        disp=disp.replace('        resolutionRow();\n\n','')
        a=nxt.index('        Profile prof = Profile.of(game());'); b=nxt.index('        String sum = PadMapUi.label'); nxt=nxt[:a]+nxt[b:]   # the game's own options are Performance's now
    if k<=3: parts+=['\n    // ---- Display\n'+disp, old('    private void picture() {')]
    else: parts+=[cut(n,'    // ---- Display: the overlay','    // ---- Controls: who plays')]
    parts+=['\n    // ---- Controls\n'+ctl, nxt, old('    private Button row(int id'), old('    private void playerOneRow() {'), '\n'+meth(n,'    private void cheatRows(dev.peanuts.ingame.Cards k) {'),
            old('    private TextView head(String t) {'), old('    private TextView note(String t) {'), old('    private AlertDialog padDialog('), '\n']
    s=n.replace(cut(n,'    // ---- Performance: how it runs now','    // ---- General: the menu itself'),''.join(parts))
    s=s.replace('import android.app.Activity;\n','import android.app.Activity;\nimport android.app.AlertDialog;\nimport android.graphics.Color;\n',1)
    ids=cut(o,'    private static final int ID_SIZE = 5000',';',True); idn=cut(n,'    private static final int ID_SIZE = 5000',';',True)
    names=re.findall(r'(ID_\w+) = \d+',ids); extra=[f'{a} = {b}' for a,b in re.findall(r'(ID_\w+) = (\d+)',idn) if a not in names and a in s]
    s=s.replace(idn,ids[:-1]+(',\n            '+', '.join(extra) if extra else '')+';')
    s=s.replace(cut(n,'    /** What the panel sets beside its own settings','interface Rows { TouchControls touch(); }\n',True),
        '''    /** The rows GameActivity adds from its on-screen controls (TouchControls) */
    interface Rows {
        void controls(LinearLayout box);   // TouchControls.controlRows
'''+('        void position(LinearLayout box);   // TouchControls.positionRows: the picture\'s position on this screen\n' if k<=3 else '        TouchControls touch();\n')+'    }\n')
    if k==2:
        s=s.replace(cut(n,'    private dev.peanuts.ingame.Row rateRow, ownRow, fgRow;','    private boolean open;'),'    private TextView fpsNow, lsfgNow;\n    private RadioGroup caps;\n')
        s=s.replace('        rateRow = ownRow = null;\n        rateSet = false;\n        fgRow = null;\n','        fpsNow = lsfgNow = null;\n        caps = null;\n')
        s=s.replace(meth(n,'    private void refresh() {'),meth(o,'    private void refresh() {'))
    return s
