import importlib.util

spec = importlib.util.spec_from_file_location("hb", "tools/hand_blueprints.py")
hb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hb)
g = hb.cottage(False)
for y in range(g.sy - 1):
    for z in range(g.sz):
        for x in range(g.sx):
            if g.g[y][z][x] == "S" and g.g[y + 1][z][x] != ".":
                print(x, y, z, g.g[y + 1][z][x])
