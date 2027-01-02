import re
D='app/src/main/java/com/chesshint/'
def ed(f,a,b,req=True):
    s=open(D+f).read()
    if req: assert a in s,(f,a)
    open(D+f,'w').write(s.replace(a,b))
E='StockfishEngine.kt'
ed(E,'MultiPV value 3','MultiPV value 5'); ed(E,'Hash value 128','Hash value 256')
s=open(D+E).read()
i=s.index('val pv1 = pvMap[1]'); ls=s.rfind('\n',0,i)+1
ind=s[ls:i]
s=s[:ls]+ind+'val engineBest = best\n'+s[ls:]
open(D+E,'w').write(s)
print(s[ls-900:ls+200])
ed(E,'.take(3).orEmpty()','.take(5).orEmpty()')
S='OverlayService.kt'
ed(S,'"Combo: " + combo.joinToString(" → ") { it.take(2) + "-" + it.substring(2, 4) } else ""','"Combo: " + combo.joinToString(" → ") { it.take(2) + "-" + it.substring(2, 4) } else "",\n            if (on("combo")) Attack.describe(curFen, combo) else ""')
ed(S,'key != "border" && key != "watch"','key != "api" && key != "border" && key != "watch"')
ed(S,'prefs.getInt("ms", 650)','prefs.getInt("ms", 3000)')
ed('RemoteApi.kt','.take(3)','.take(5)')
ed('MainActivity.kt','isChecked = prefs.getBoolean(key, true)','isChecked = prefs.getBoolean(key, key != "api")')
ed('MainActivity.kt','"ms", 650, 200, 3000','"ms", 3000, 200, 10000')
ed('CommentaryGenerator.kt','gemini-2.0-flash-lite:','gemini-3.5-flash-lite:')
ed('CommentaryGenerator.kt','gemini-2.0-flash:','gemini-3.8-flash:')
s=open(D+'CommentaryGenerator.kt').read()
s=re.sub(r'("maxOutputTokens",\s*)\d+',r'\g<1>1024',s); open(D+'CommentaryGenerator.kt','w').write(s)
