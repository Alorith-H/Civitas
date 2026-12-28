"""Guilds, service buildings and civic works. Coordinates are surveyed roof bays.
Keep working machinery, paths and storage from the ground-floor survey.
Each row describes the principal roof and a specific secondary bay or lantern.
"""
from draw import build, span

# Bounds, first eave, ridge axis, principal carpentry, new cross-bay centre and span.
BAYS = {
    "orchard": (3,15,9,15,5,"x","fruit",6,4),
    "ranch": (0,8,1,8,5,"z","byre",4,4),
    "fishery": (1,15,9,14,5,"x","nets",11,6),
    "quarry": (5,18,1,13,6,"x","stone",9,6),
    "hunting_lodge": (2,12,1,11,5,"z","antlers",7,4),
    "apiary": (2,14,7,13,5,"x","honey",8,6),
    "blacksmith": (4,13,1,11,5,"z","forge",8,6),
    "carpentry": (2,14,0,9,5,"x","truss",8,8),
    "stonemason": (1,13,1,9,5,"x","stone",7,6),
    "toolsmith": (1,11,0,10,5,"z","forge",6,4),
    "weaponsmith": (1,15,1,11,5,"x","blade",8,6),
    "armorer": (1,11,1,11,7,"z","shield",6,6),
    "kitchen": (1,11,1,11,5,"x","hearth",6,4),
    "brewery": (5,15,1,13,5,"z","malt",10,6),
    "smeltery": (1,15,5,13,6,"x","forge",8,8),
    "sawmill": (3,17,1,11,6,"x","truss",12,6),
    "weaving_house": (1,13,1,11,6,"x","cloth",7,4),
    "tannery": (5,15,1,11,5,"z","hides",10,6),
    "mill": (3,13,3,14,5,"z","sails",8,4),
    "waystation": (0,8,1,9,5,"z","post",4,4),
    "dock": (1,7,8,14,6,"x","nets",4,4),
    "warehouse_branch": (1,13,1,11,7,"x","hoist",7,6),
    "school": (1,15,1,13,6,"x","bell",8,6),
    "library": (1,15,1,13,7,"x","books",8,4),
    "clinic": (1,13,1,11,6,"x","cross",7,6),
    "church": (2,12,1,16,6,"z","spire",7,6),
    "shrine": (2,16,1,10,6,"x","shrine",9,8),
    "council_hall": (1,17,1,13,7,"z","crown",9,8),
    "archive": (1,13,1,11,7,"x","stone",7,4),
    "outpost": (1,9,1,8,5,"z","pennon",5,4),
    "barracks": (0,8,1,12,5,"z","bunks",4,6),
    "city_gate": (0,6,1,9,6,"z","gate",3,4),
    "shop": (0,10,0,9,6,"x","cloth",5,6),
    "trading_post": (0,7,1,13,6,"z","scales",4,4),
    "tavern": (1,15,1,13,5,"x","hearth",8,8),
}
LANDMARKS = {"well", "bridge", "plaza", "monument", "watchtower", "city_wall"}
KINDS = set(BAYS) | LANDMARKS


def draw(g):
    if g.k in LANDMARKS:
        g.survey(40)
        landmark(g)
    else:
        a,b,n,s,h,axis,motif,c,width = BAYS[g.k]
        wings = [(a,b,n,s,h,axis,c,width)]
        if g.k in ("ranch", "barracks", "city_gate", "trading_post"):
            wings.append((g.w-1-b,g.w-1-a,n,s,h,axis,g.w-1-c,width))
        if g.k == "waystation":
            wings.append((11,18,1,12,5,"x",15,4))
        g.survey(40)
        for a,b,n,s,h,axis,c,width in wings:
            bay(g,a,b,n,s,h,axis,c,width,motif)
        emblem(g, motif)
    # The historical title/summary describes the trade, not a time period.
    return g.description


def bay(g,a,b,n,s,h,axis,c,width,motif):
    t = g.t
    for (x,z,y),m in list(g.v.items()):
        if not (a<=x<=b and n<=z<=s):
            continue
        if y>=h:
            g.put(x,z,y,None)
        elif m in ("oak_log","spruce_log","dark_oak_log") and y>=1:
            g.put(x,z,y,g.post)
        elif m in ("oak_planks","spruce_planks","birch_planks") and y>1 and (x in (a+1,b-1) or z in (n+1,s-1)):
            g.put(x,z,y,g.post if y==h-1 or x in (a+1,b-1) and z in (n+1,s-1) else g.wall)
        elif m=="cobblestone" and y>0:
            g.put(x,z,y,g.stone)
    shape = g.pick("half" if axis=="z" else "hip", "gable" if axis=="x" else "hip", "half", "gable")
    tile = g.tile
    if motif in ("stone","shield","gate","crown") and t>=3:
        tile = "deepslate_bricks" if t==3 else "deepslate_tiles"
    if motif in ("fruit","byre","antlers","hides","truss") and t>=3:
        tile = "dark_oak_planks" if t==3 else "bricks"
    g.roof(a,b,n,s,h,shape,axis,tile,2 if t==1 or t==2 and axis=="x" else 1)
    if t>=2:
        left,right = c-width//2,c+width//2
        g.roof(left,right,s-min(4,s-n),s,h+1,"half" if t==2 else "gable",tile=tile)
        for x in (left,right):
            g.put(x,s,h,g.cap)
        g.put(c,s,h+1,g.post)
    if t>=3:
        if axis=="z":
            z = n+(s-n)//2
            g.roof(a,b,z-2,z+2,h+2,"gable","x","dark_oak_planks")
        else:
            for x in (a+2,b-2):
                g.roof(x-2,x+2,n,n+min(4,s-n),h+1,tile="spruce_planks")
    if t==4:
        g.put(c,s,h+2,g.inlay)
        g.put(c,s,h+width//2+3,"stone_brick_wall")
        if motif in ("bell","honey","scales","crown","shield","pennon","malt","post","gate"):
            x,z=(a+b)//2,(n+s)//2
            g.turret(x,z,g.peak(x,z),1,"bricks")


def emblem(g, motif):
    a,b,n,s,h,axis,_,c,width = BAYS[g.k]
    t = g.t
    if motif in ("hearth","forge","blade","malt"):
        x = b-1 if motif!="malt" else a+2
        z = n+2
        g.flue(x,z,h,h+4+t, double=t>=3)
    if motif in ("truss","hoist","stone"):
        z = min(s+1, g.d-1)
        g.pad(c,c,s-2,z,h+2,g.post)
        if t>=2:
            g.post_at(c,z,h,h+1,"chain")
    if motif=="cross":
        for x,z in ((c,s),(c-1,s),(c+1,s)):
            g.put(x,z,h+1,"red_wool")
        g.post_at(c,s,h,h+2,"red_wool")
    if motif in ("books","cloth","hides","fruit","nets","byre","shrine"):
        for x in span(a+1,b-1):
            if t>=2 and (x-a)%3==1:
                g.put(x,s,h,"red_wool" if motif in ("books","cloth","shrine") else "green_wool")
    if motif in ("spire","sails"):
        x,z=(11,14) if motif=="spire" else (8,8)
        base=g.peak(x,z)
        g.turret(x,z,base,t+1,"deepslate_tiles" if motif=="spire" else "dark_oak_planks")
        if motif=="sails":
            y=base+t+2
            g.pad(x,x,z,g.d-2,y,g.post)
            for i in range(1,3+t//2):
                for dx,dy in ((1,0),(-1,0),(0,1),(0,-1)):
                    g.put(x+dx*i,g.d-2,y+dy*i,g.post)
                    g.put(x+dx*i+dy,g.d-2,y+dy*i-dx,"white_wool")
    if motif=="bunks":
        g.post_at(8,3,4,10)
        g.put(8,3,10,g.cap)
    if motif=="gate":
        g.post_at(7,5,6,8)
        g.pad(6,12,4,6,5,g.post)
        if t>=2:
            g.roof(6,12,3,7,6,"hip" if t==2 else "gable","x")
        if t>=3:
            g.roof(7,11,3,7,7,tile="bricks")


def landmark(g):
    t = g.t
    if g.k == "well":
        g.survey(4)
        g.v = {p:m for p,m in g.v.items() if p[2]<5}
        g.roof(1,7,1,6,5,g.pick("hip","half","gable","gable"),"z",slope=2 if t<=2 else 1)
        if t>=3:
            g.roof(1,7,2,5,6,axis="x",tile="spruce_planks")
        if t==4:
            g.turret(4,3,8,1)
    elif g.k=="bridge":
        for z in (7,11):
            g.roof(1,7,z-1,z+1,5,"half" if t==1 else "gable",slope=2 if t<=2 else 1)
        if t>=2:
            g.roof(1,7,6,12,5,"gable")
        if t>=3:
            for z in (4,14):
                for x in (1,7):
                    g.post_at(x,z,0,4)
                g.roof(0,8,z-1,z+1,5,"half")
        if t==4:
            g.turret(4,9,8,1)
    elif g.k=="watchtower":
        g.v = {p:m for p,m in g.v.items() if p[2]<11}
        g.roof(1,9,0,8,11,g.pick("half","gable","hip","gable"),"z",slope=2 if t==1 else 1)
        if t>=3:
            g.roof(1,9,1,7,12,axis="x",tile="dark_oak_planks")
        if t==4:
            g.post_at(5,4,16,19,"spruce_fence")
            g.pad(6,7,4,4,18,"red_wool")
    elif g.k=="city_wall":
        for x in span(0,18):
            for z in (2,3):
                g.post_at(x,z,1,4,g.stone if t>=2 else g.post)
            if x%3==0:
                g.put(x,2,6,g.cap)
        if t>=2:
            for x in (6,11):
                g.post_at(x,4,5,7)
            g.roof(5,13,1,5,8,"hip" if t==2 else "gable","x")
        if t>=3:
            for x in (2,16):
                g.turret(x,2,6,1)
        if t==4:
            g.roof(7,11,1,5,9,tile="bricks")
    elif g.k=="plaza":
        for x in (3,15):
            g.roof(x-2,x+2,1,4,6,"hip" if t==1 else "gable")
        if t>=2:
            for x in (6,11):
                g.post_at(x,2,0,5)
            g.roof(5,13,1,4,6,axis="x")
        if t>=3:
            g.turret(9,9,4,1)
        if t==4:
            g.roof(6,12,1,4,7,tile="bricks")
    else:
        g.pad(5,7,4,6,7,g.stone)
        g.put(6,5,8,g.cap)
        if t>=2:
            g.roof(4,8,3,7,8,"hip")
        if t>=3:
            for x in (4,8):
                for z in (3,7):
                    g.post_at(x,z,0,7,g.stone)
                    g.put(x,z,8,g.cap)
        if t==4:
            g.post_at(6,5,11,13,"stone_brick_wall")
            g.put(6,5,14,"yellow_terracotta")


if __name__ == "__main__":
    build(draw, KINDS)
