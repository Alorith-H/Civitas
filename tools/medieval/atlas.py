"""Schematic isometric atlas of actual blueprint cells. Requires Pillow and DejaVu Sans."""
import json
from functools import lru_cache
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
from draw import SURVEY, DATA, decode

OUT = Path(__file__).resolve().parents[2] / "docs/medieval/atlas"
BG = "#f4f0e5"
COLORS = {
    "civitas:": "cd8640", "lantern": "ffbc47", "grass": "73945c", "leaves": "497441",
    "glass": "76aaa9", "water": "5293a8", "fence": "86532f", "spruce_log": "573722",
    "dark_oak": "543821", "oak_log": "705033", "spruce": "90603a", "oak": "b28754",
    "birch": "dec28a", "deepslate": "475064", "stone_brick": "949287", "cobblestone": "807c71",
    "brick": "a6543a", "white": "e6d8bc", "yellow": "d9a140", "terracotta": "b97957",
    "red": "ad3e31", "green": "63754a", "blue": "426b93", "copper": "418e7b", "iron": "98a1a0",
    "calcite": "f3ead5", "chest": "ba7d35", "dirt": "886444", "wheat": "d6b14a",
    "carrot": "83ac36", "log": "865634", "hay": "c6972b", "sand": "d5b784",
    "barrel": "96643b", "wool": "b6a081", "stone": "96968e", "concrete": "b5b4ad",
}


@lru_cache(None)
def tones(m):
    color = next((v for k,v in COLORS.items() if k in m), "9c8567")
    return [tuple(min(255,int(x*s)) for x in bytes.fromhex(color)) for s in (1.16,.87,.65)]


def view(grid,scale):
    # Southwest and southeast faces, looking at local +Z. Painter's order is cell depth.
    pic = Image.new("RGB",(540,452),BG)
    pen = ImageDraw.Draw(pic)
    def p(x,z,y):
        return ((x-z)*scale,(x+z)*scale*.46-y*scale*1.12)
    pts = [p(*v) for v in grid]
    cx,cy = [sum((min(a),max(a)))/2 for a in zip(*pts)]
    for x,z,y in sorted(grid,key=lambda v: (sum(v),v[2])):
        m = grid[x,z,y]
        u,v = p(x,z,y)
        u,v = 270+u-cx,227+v-cy
        h = .5 if m.endswith("_slab") else .1 if m.endswith("_carpet") else 1
        r = .32 if m.endswith(("_fence","_wall","chain","lantern")) else 1
        w = scale*r
        b = .46*w
        height = 1.12*h*scale
        top,left,right = tones(m)
        if (x,z+1,y) not in grid or r!=1 or grid[x,z+1,y].endswith("_slab"):
            pen.polygon([(u-w,v),(u,v+b),(u,v+b-height),(u-w,v-height)],left)
        if (x+1,z,y) not in grid or r!=1 or grid[x+1,z,y].endswith("_slab"):
            pen.polygon([(u+w,v),(u,v+b),(u,v+b-height),(u+w,v-height)],right)
        if (x,z,y+1) not in grid or h!=1 or grid[x,z,y+1].endswith(("_fence","_wall","chain","lantern")):
            pen.polygon([(u-w,v-height),(u,v-height-b),(u+w,v-height),(u,v-height+b)],top)
    return pic.resize((270,226),Image.Resampling.LANCZOS)


def main():
    OUT.mkdir(exist_ok=True)
    font = ImageFont.truetype("DejaVuSans-Bold.ttf",18)
    small = ImageFont.truetype("DejaVuSans.ttf",14)
    files = sorted(SURVEY.rglob("*.json"))
    links = ["# 中世纪蓝图图集", "", "按蓝图方块坐标绘制。最左列为 R230 旧版最高级，右侧四列为新 I 至 IV 级。每行使用同一比例，颜色为材料示意，未模拟游戏光照与方块模型。", ""]
    for i in range(0,len(files),8):
        sheet=Image.new("RGB",(1550,1880),BG)
        pen=ImageDraw.Draw(sheet)
        pen.rectangle((0,0,1550,58),"#253735")
        for col, label in enumerate(("CIVITAS   /   %02d"%(i//8+1),"R230   ·   IV","I","II","III","IV")):
            pen.text((22 if not col else 335+270*(col-1),29),label,fill="#e5c983" if col==1 else "#f8f5e6",font=font,anchor="lm" if not col else "mm")
        names=[]
        for row,path in enumerate(files[i:i+8]):
            rel=path.relative_to(SURVEY)
            old,new=[json.loads((root/rel).read_text(encoding="utf8")) for root in (SURVEY,DATA)]
            w,_,d=new["size"]
            y=62+row*226
            label=path.stem.replace("_"," ")
            names.append(new["name"])
            pen.text((16,y+86),label,fill="#293932",font=font)
            pen.text((16,y+114),f"{w} × {d}",fill="#895c36",font=small)
            if path.stem=="builder_hut":
                style=rel.parts[1] if rel.parts[0]=="styles" else "local"
                pen.text((16,y+139),style+(" / T" if "traditional" in rel.parts else ""),fill="#526961",font=small)
            grids=[decode(old,3)]+[decode(new,j) for j in range(4)]
            scale=min(492/(w+d),386/max(max(.46*(x+z)-1.12*y for x,z,y in g)-min(.46*(x+z)-1.12*y for x,z,y in g)+2 for g in grids))
            for col,grid in enumerate(grids):
                sheet.paste(view(grid,scale),(200+col*270,y))
            pen.line((16,y,1530,y),fill="#d5cebc")
        pen.line((470,58,470,1870),fill="#baa479",width=2)
        name=f"page-{i//8+1:02}.png"
        sheet.save(OUT/name)
        links.append(f"- [{i//8+1:02}　{'、'.join(names)}]({name})")
    (OUT/"README.md").write_text("\n".join(links)+"\n",encoding="utf8")


if __name__=="__main__":
    main()
