"""Offline failure-path checks, run with python -B tools/test_acceptance.py."""
import contextlib
import io
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import acceptance as suite
from check_blueprints import check_layers


class BlueprintTests(unittest.TestCase):
    def setUp(self):
        self.data = dict(size=[3, 3, 3], anchor=dict(x=0, y=0, z=0),
                         palette={"O": "minecraft:oak_slab", "P": "minecraft:oak_leaves",
                                  "d": "minecraft:birch_door", "g": "minecraft:glass_pane",
                                  "k": "minecraft:barrel", "t": "minecraft:oak_trapdoor"})
        self.layers = [["OOO"] * 3, ["...", ".g.", ".d."], ["...", ".g.", "._."]]

    def check(self):
        return check_layers(self.data, self.layers, "L2")

    def test_palette_and_reserved_air(self):
        self.assertEqual([], self.check())
        self.data["palette"]["g"] = "minecraft:light_blue_stained_glass"
        self.assertEqual([], self.check())
        self.layers[1] = ["...", ".P.", "Ot."]
        self.layers[2] = ["..."] * 3
        self.assertEqual(["L2 no door", "L2 windows missing N,S,W,E"], self.check())

    def test_obstructed_door(self):
        self.layers[1][2] = "kd."
        self.layers[2] = ["...", "g..", ".O."]
        self.assertEqual(["L2 door blocked above 1,1,2 by O",
                          "L2 furniture blocks door at 0,2"], self.check())

    def test_open_plot(self):
        self.data["open_plot"] = True
        self.layers[1] = self.layers[2] = ["..."] * 3
        self.assertEqual([], self.check())
        self.layers[0][2] = "O.O"
        self.assertEqual(["L2 blocked open street entrance"], self.check())

    def test_broken_upper_layer(self):
        self.layers[2].pop()
        self.assertEqual(["L2 depth y=2"], self.check())



class AcceptanceTests(unittest.TestCase):
    def test_offline_gradle_paths(self):
        folder = suite.ROOT / 'build' / 'test prepare'
        env = {'CIVITAS_GRADLE': '/local tools/gradle', 'CIVITAS_MC_HOME': '/游戏 files',
               'MINECRAFT_HOME': '/fallback'}
        with patch.dict(suite.os.environ, env), patch.object(suite, 'run') as run:
            suite.prepare(folder, 100, {'regression', 'gather'})
        self.assertEqual(run.call_args.args[0], [
            '/local tools/gradle', '--offline', '--no-daemon', '--console=plain',
            '-Pminecraft_home=/游戏 files', 'logicCore', 'regression', 'needActivity',
            '-PconstructionSmoke=true', '-PisolatedGameDir=build/test prepare', 'exportSmokeLaunch'])

    def test_default_gradle_wrapper(self):
        folder = suite.ROOT / 'build'
        with patch.dict(suite.os.environ, {}, clear=True), patch.object(suite, 'run') as run:
            suite.prepare(folder, 100, {'regression'})
        wrapper = ([str(suite.ROOT / 'gradlew.bat')] if suite.os.name == 'nt'
                   else ['sh', str(suite.ROOT / 'gradlew')])
        self.assertEqual(run.call_args.args[0], wrapper + [
            '--offline', '--no-daemon', '--console=plain', 'logicCore', 'regression', 'needActivity'])

    def test_logic_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            tests = root / 'negative'
            tests.mkdir()
            (tests / 'LogicCoreTests.java').write_text(
                'package com.civitas.ai.core; public class LogicCoreTests {'
                ' public static void main(String[] args) {assert false : "negative-control";}}',
                encoding='utf8')
            real = suite.logic
            with patch.object(suite, 'BUILD', root), patch.object(sys, 'argv', ['runner', '--case', 'logic']), \
                    patch.object(suite, 'logic', lambda f, d: real(f, d, tests)):
                self.assertEqual(1, suite.main())
            self.assertIn('negative-control', next(root.rglob('logic.log')).read_text(errors='replace'))

    def test_timeout(self):
        with tempfile.TemporaryDirectory() as tmp:
            def sleeper(folder, deadline, record):
                suite.run([sys.executable, '-c', 'import time;time.sleep(15)'], folder / 'log', deadline)
            start = time.monotonic()
            row = suite.execute(Path(tmp), 'sleep', {'timeout': 1}, sleeper)
            self.assertEqual('TIMEOUT', row['status'])
            self.assertLess(time.monotonic() - start, 10)

    def test_invalid_tag(self):
        with patch.object(sys, 'argv', ['runner', '--tag', 'unknown']), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as exc:
                suite.main()
            self.assertEqual(2, exc.exception.code)


if __name__ == '__main__':
    unittest.main()
