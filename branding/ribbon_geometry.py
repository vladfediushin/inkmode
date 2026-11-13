# Exact ribbon geometry: the ribbon's top edge is a piece of the page's own top curve,
# and the page is cut where the ribbon lies, so no sliver of page shows above the ribbon.
import json
TOP = [(53,30),(63,22),(79,20),(94,22)]      # right page top, spine -> outer edge
BOT = [(94,78),(79,76),(63,78),(53,86)]      # right page bottom, outer edge -> spine
X1, X2 = 63.4, 71.6                          # ribbon sides
EPS = 0.15                                   # ribbon overhangs the page cut (color versions)
GAP = 1.6                                    # page-to-ribbon gap (one-color version)

def lerp(a,b,t): return (a[0]+(b[0]-a[0])*t, a[1]+(b[1]-a[1])*t)
def split(c,t):
    p01,p12,p23=lerp(c[0],c[1],t),lerp(c[1],c[2],t),lerp(c[2],c[3],t)
    a,b=lerp(p01,p12,t),lerp(p12,p23,t); m=lerp(a,b,t)
    return [c[0],p01,a,m],[m,b,p23,c[3]]
def pt(c,t):
    return split(c,t)[0][3]
def t_at_x(c,x):
    lo,hi=0.0,1.0
    inc = c[3][0]>c[0][0]
    for _ in range(80):
        mid=(lo+hi)/2
        if (pt(c,mid)[0]<x)==inc: lo=mid
        else: hi=mid
    return (lo+hi)/2
def seg(c,x0,x1):
    """Sub-curve of c between x0 and x1, in c's own direction."""
    t0,t1=sorted((t_at_x(c,x0),t_at_x(c,x1)))
    _,right=split(c,t0)
    u=(t1-t0)/(1-t0)
    return split(right,u)[0]
f=lambda v: f"{v:.3f}".rstrip('0').rstrip('.')
P=lambda p: f"{f(p[0])} {f(p[1])}"
C=lambda c: f"C{P(c[1])} {P(c[2])} {P(c[3])}"

def page_pieces(xa,xb):
    """Right page with a full-height cut between xa and xb: two closed pieces."""
    inner_top=seg(TOP,TOP[0][0],xa); outer_top=seg(TOP,xb,TOP[3][0])
    outer_bot=seg(BOT,BOT[0][0],xb); inner_bot=seg(BOT,xa,BOT[3][0])
    a=f"M{P(TOP[0])}{C(inner_top)}L{P(inner_bot[0])}{C(inner_bot)}Z"
    b=f"M{P(outer_top[0])}{C(outer_top)}L{P(TOP[3])}L{P(BOT[0])}{C(outer_bot)}Z"
    return a+b
def ribbon(xa,xb):
    top=seg(TOP,xa,xb)
    mid=(xa+xb)/2
    return f"M{P(top[0])}{C(top)}L{f(xb)} 97L{f(mid)} 92L{f(xa)} 97Z"

out={
 "left":"M47 30C37 22 21 20 6 22V78C21 76 37 78 47 86Z",
 "right_color":page_pieces(X1,X2),
 "ribbon_color":ribbon(X1-EPS,X2+EPS),
 "right_mono":page_pieces(X1-GAP,X2+GAP),
 "ribbon_mono":ribbon(X1,X2),
}
print(json.dumps(out,indent=1))
