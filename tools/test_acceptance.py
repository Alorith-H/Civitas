"""Offline failure-path checks, run with python -B tools/test_acceptance.py."""
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import time
import unittest
import zlib
from unittest.mock import patch

import acceptance as suite
import glass_audit as glass
import kelp_audit as kelp
import nugget_audit as nuggets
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



class NuggetTests(unittest.TestCase):
    def test_only_separate_supplied_branch_at_normal_speed(self):
        # Deliveries stay at 20 TPS; no-new-supply --after-nuggets may use 120 TPS observation.
        deliveries = ('--supply-lantern-nuggets', '--supply-next-lantern')
        modes = ('--after-nuggets',) + deliveries
        for mode in modes:
            rate120 = [] if mode == '--after-nuggets' else [['--continue-start', 'prior.json', '--start-rate', '120']]
            for argv in ([], *rate120,
                         *(['--continue-start', 'prior.json', option] for option in (
                             *(x for x in modes if x != mode), '--after-lantern', '--supply-lantern-iron', '--supply-rations',
                             '--supply-flower-meal', '--check-seed-handoff', '--stop-at-campfire', '--stop-at-glass'))):
                with self.subTest(mode=mode, argv=argv), patch.object(sys, 'argv', ['runner', mode, *argv]), \
                        contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                    suite.main()

    def test_one_exact_chest_transfer_one_recipe_and_matching_lantern(self):
        maker = 'bbc8745f-f3c5-4347-8e03-7b0728149df4'
        pos = 'BlockPos{x=124, y=73, z=166}'
        rows = [f'NUGGETS offered step=627 held=1 count=7 torches=2 box=BlockPos{{x=132, y=69, z=176}} target={pos}',
                f'Fittings 1 minecraft:lantern paid={{minecraft:torch=1, minecraft:iron_nugget=8}} maker={maker}',
                'SURVIVAL lantern confirmed [Civitas] 市政厅已装好灯笼（124, 73, 166），施工进度 628/1153。',
                f'NUGGETS installed step=628 target={pos} remaining=0 torches=1 replies=1']
        def check(text):
            nuggets.replay(text, {maker}, 627, 1, 7, 2)
        text = '\n'.join(rows)
        check(text)
        craft = f'Fittings 4 minecraft:torch paid={{minecraft:charcoal=1, minecraft:stick=1}} maker={maker}'
        cooked = text.replace(rows[1], craft + '\n' + rows[1]).replace('torches=1 replies', 'torches=5 replies')
        check(cooked)  # charcoal already available
        kiln = 'BlockPos{x=121, y=71, z=158}'
        load = f'Charcoal loaded {kiln} log=minecraft:oak_log fuel=minecraft:stick x2'
        sticks = f'Fittings 4 minecraft:stick paid={{minecraft:oak_planks=2}} maker={maker}'
        collect = f'Charcoal collected {kiln}'
        burned = cooked.replace(craft, '\n'.join([load, sticks, collect, craft]))
        check(burned)
        check(burned.replace('stick x2', 'oak_log x1'))
        check(burned.replace('minecraft:charcoal=1, minecraft:stick=1', 'minecraft:stick=1, minecraft:charcoal=1'))
        for old, new in [('charcoal=1', 'charcoal=2'), ('stick=1', 'stick=0'), ('planks=2', 'planks=1'),
                         ('stick x2', 'stick x1'), (collect, ''), (load, ''), (collect, collect.replace('121', '122')),
                         (load, load + '\n' + load), (sticks, sticks.replace(maker, 'a'))]:
            with self.subTest(old=old, new=new), self.assertRaises(ValueError):
                check(burned.replace(old, new))
        with self.assertRaises(ValueError):
            check(burned.replace(load, 'TEMP').replace(collect, load).replace('TEMP', collect))
        with self.assertRaises(ValueError):
            check(text.replace('torches=1 replies', 'torches=5 replies'))
        for row in rows:
            for bad in (text.replace(row, ''), text + '\n' + row):
                with self.assertRaises(ValueError):
                    check(bad)
        for old, new in [('held=1', 'held=0'), ('count=7', 'count=8'), ('nugget=8', 'nugget=7'),
                         ('torch=1', 'torch=2'), ('124, 73', '125, 73'), ('step=628', 'step=629'),
                         ('remaining=0', 'remaining=1'), ('torches=1 replies', 'torches=0 replies'), (maker, 'a')]:
            with self.subTest(old=old), self.assertRaises(ValueError):
                check(text.replace(old, new))
        with self.assertRaises(ValueError):
            check('\n'.join([rows[0], rows[2], rows[1], rows[3]]))

    def test_keep_all_top_ups_and_reject_substitutions(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp) / 'game'
            game.mkdir()
            (game.parent / 'restart.log').write_text('')
            tokens = ['bbc8745f-f3c5-4347-8e03-7b0728149df4', 'd554f03d-4bd3-4ea4-92c2-5614972ccdbf']
            paths = [game / f'nugget-delivery-{token}.txt' for token in tokens]
            lines = [f'world town hall {tokens[0]} 627 1 7 2', f'world town hall {tokens[1]} 628 0 8 1']
            for path, line in zip(paths, lines):
                path.write_text(line)
            proof = dict(config=dict(after_lantern=True, after_nuggets=True), previous_steps=629,
                         phases=[dict(id='later', closed=dict(steps=650))], lantern_receipt='world town hall raw 490',
                         nugget_receipt='\n'.join(reversed(lines)), external_iron_nuggets=15)

            def check():
                return nuggets.history(game, proof, 'world', 'town hall')

            self.assertEqual(paths[::-1], check())
            for key, bad in [('nugget_receipt', lines[0]), ('external_iron_nuggets', 8), ('previous_steps', 628)]:
                with patch.dict(proof, {key: bad}), self.assertRaises(ValueError):
                    check()
            for key in ('nuggets', 'next_lantern'):
                with patch.dict(proof['config'], {key: True}), self.assertRaises(ValueError):
                    check()
            for bad in ('628 0 7 1', '627 0 8 1', '630 0 8 1'):
                paths[1].write_text(lines[1].replace('628 0 8 1', bad))
                with self.assertRaises(ValueError):
                    check()
            paths[1].write_text(lines[1])
            paths[0].unlink()
            with self.assertRaises(ValueError):
                check()

    def test_retain_or_reject_both_receipts(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp) / 'game'
            game.mkdir()
            token = 'bbc8745f-f3c5-4347-8e03-7b0728149df4'
            marker = game / f'nugget-delivery-{token}.txt'
            line = f'world town hall {token} 627 1 7 2'
            marker.write_text(line)
            log = game.parent / 'restart.log'
            log.write_text('')
            proof = dict(config=dict(after_lantern=True, after_nuggets=True), previous_steps=640,
                         phases=[dict(id='later', closed=dict(steps=657))], lantern_receipt='world town hall raw 490',
                         nugget_receipt=line, external_iron_nuggets=7)
            def inspect():
                return nuggets.history(game, proof, 'world', 'town hall')
            self.assertEqual([marker], inspect())
            for bad in (line.replace('627', '641'), line.replace('1 7', '1 6'), line.replace('town', 'other')):
                marker.write_text(bad)
                with self.assertRaises(ValueError):
                    inspect()
            marker.write_text(line)
            log.write_text('NUGGETS offered step=643')
            with self.assertRaises(ValueError):
                inspect()
            proof['config'].clear()
            with self.assertRaises(ValueError):
                inspect()


class GlassTests(unittest.TestCase):
    site = '166ae3b9-47f2-4c98-a310-1b21cb8004b6'
    pos = 'BlockPos{x=121, y=71, z=158}'
    load = f'Glass loaded {pos} input=6 minecraft:sand fuel=4'
    take = f'Glass collected {pos} minecraft:glass count=6'

    def furnace(self):
        import uuid
        marker = uuid.UUID(self.site).bytes
        return dict(id='minecraft:furnace', x=121, y=71, z=158, BurnTime=81, CookTime=20, CookTimeTotal=200,
                    NeoForgeData={'civitas_glass_site': [int.from_bytes(marker[i:i+4], 'big', signed=True)
                                                        for i in range(0, 16, 4)]},
                    Items=[dict(Slot=0, id='minecraft:sand', count=5),
                           dict(Slot=1, id='minecraft:oak_planks', count=3),
                           dict(Slot=2, id='minecraft:glass', count=1)])

    def test_real_batch_slots_only(self):
        e = self.furnace()
        self.assertEqual(dict(sand=5, fuel=3, glass=1, cook=20, burn=81), glass.slots(e, self.site))
        for changes in [dict(NeoForgeData={}), dict(id='minecraft:chest'), dict(BurnTime=42),
                        dict(CookTime=200), dict(CookTimeTotal=100), dict(Items=e['Items'][:2]),
                        dict(Items=e['Items'] + [e['Items'][0]]),
                        dict(Items=[dict(e['Items'][0], count=4)] + e['Items'][1:])]:
            with self.assertRaises(ValueError):
                glass.slots(dict(e, **changes), self.site)
        with self.assertRaises(ValueError):
            glass.slots(e, '166ae3b9-47f2-4c98-a310-1b21cb8004b7')

    def test_saved_batch_needs_real_load_after_progress(self):
        e = self.furnace()
        stop = f'SURVIVAL glass kiln={self.pos} sand=5 glass=1 steps=467 site={self.site}'
        with tempfile.TemporaryDirectory() as tmp, patch.object(glass, 'chunk', return_value=b'chunk'), \
                patch.object(glass, 'parse', return_value={'block_entities': [e]}):
            world = Path(tmp)
            (world / 'region').mkdir()
            (world / 'region' / 'r.0.0.mca').touch()
            log = world / 'restart.log'
            log.write_text(f'{self.load}\n{stop}\n')
            self.assertEqual([121, 71, 158], glass.checkpoint(world, log, self.site, 464, 467)['pos'])
            for rows, lo, hi in [([self.load, stop], 467, 467), ([self.load, stop], 464, 468),
                                 ([stop], 464, 467), ([self.load, stop, stop], 464, 467),
                                 ([stop, self.load], 464, 467), ([self.load, self.load, stop], 464, 467),
                                 ([self.load, self.take, stop], 464, 467),
                                 ([self.load.replace('fuel=4','fuel=3'), stop], 464, 467)]:
                log.write_text('\n'.join(rows))
                with self.assertRaises(ValueError):
                    glass.checkpoint(world, log, self.site, lo, hi)

    def test_first_pickup_after_restart_is_same_six(self):
        opening = dict(pos=[121, 71, 158], glass=5, sand=1)
        self.assertEqual(6, glass.check_collection([self.take, self.load, self.take], opening)['collected'])
        for rows in [[], [self.load, self.take], [self.take, self.take], [self.take.replace('121', '126')],
                     [self.take.replace('count=6', 'count=5')], [self.take, self.load, self.load]]:
            with self.assertRaises(ValueError):
                glass.check_collection(rows, opening)

    def test_first_cook_is_only_accepted_for_lit_ordinary_batches(self):
        first = self.furnace()
        first['Items'].pop()
        first['Items'][0]['count'] = 6
        first.update(CookTime=96, BurnTime=205)
        self.assertEqual(0, glass.slots(first, self.site, allow_first_cook=True)['glass'])
        with self.assertRaises(ValueError):
            glass.slots(first, self.site)
        for cook, burn in [(0, 300), (96, 0), (96, 210)]:
            with self.assertRaises(ValueError):
                glass.slots(dict(first, CookTime=cook, BurnTime=burn), self.site, allow_first_cook=True)

    def test_glass_replay_reconciles_both_sides(self):
        src = Path('before/game/saves/test')
        dst = Path('after/game/saves/test')
        empty = dict(id='minecraft:furnace', Items=[])
        def replay(prior, current, closing):
            with patch.object(glass, 'log_text', side_effect=[prior, current]), \
                    patch.object(glass, 'saved_furnace', side_effect=[self.furnace(), closing]):
                return glass.audit(src, dst, self.site, set(), Path('after/restart.log'))

        self.assertIsNone(replay(self.load, self.take, empty)['closing'])
        later = self.take + '\n' + self.load
        self.assertEqual(1, replay(self.load, later, self.furnace())['closing']['glass'])
        for old, new, end in [(self.take, self.take, empty), (self.load, self.take, self.furnace()),
                              (self.load, later, empty), (self.load, self.load, empty),
                              (self.load, self.take + '\n' + self.load.replace('121', '99'), self.furnace())]:
            with self.assertRaises(ValueError):
                replay(old, new, end)

    def test_glass_replay_only_runs_alone(self):
        for other in [['--audit-kelp', 'x'], ['--case', 'regression'], ['--continue-start', 'x']]:
            with patch.object(sys, 'argv', ['runner', '--audit-glass', 'x', *other]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as exc:
                suite.main()
            self.assertEqual(2, exc.exception.code)

    def test_glass_stop_rejects_new_supplies(self):
        for option in (None, '--supply-lantern-iron', '--supply-rations', '--supply-flower-meal',
                       '--check-seed-handoff', '--stop-at-campfire'):
            argv = ['runner', '--stop-at-glass']
            if option:
                argv.extend(['--continue-start', 'world', option])
            with patch.object(sys, 'argv', argv), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as exc:
                    suite.main()
                self.assertEqual(2, exc.exception.code)


class KelpTests(unittest.TestCase):
    cut = 'Compost gathered kelp worker=b pos=BlockPos{x=-1, y=61, z=33} held=1 water=true root=true'
    feed = 'Compost fed kelp worker=a stage=5 held=1 remaining=0'

    def test_saved_cargo_and_unmarked_stock(self):
        before = {'a': (2, 1), 'b': (0, 0)}
        after = {'a': (1, 0), 'b': (1, 1)}
        cuts, counts = kelp.reconcile([self.cut, self.feed], before, after)
        self.assertEqual({(-1, 33): 61}, cuts)
        self.assertEqual(dict(initial=1, gathered=1, fed=1, remaining=1, columns=1), counts)
        self.assertEqual((2, 1), before['a'])
        self.assertEqual({}, kelp.reconcile([self.feed], {'a': (2, 1)}, {'a': (1, 0)})[0])

    def test_campfire_inputs_are_not_compost(self):
        fire = 'Founding campfire worker=b pos=BlockPos{x=125, y=71, z=168} held=0 remaining=0 duration=600'
        before, after = {'a': (2, 1), 'b': (0, 0)}, {'a': (1, 0), 'b': (0, 0)}
        cuts, counts = kelp.reconcile([self.cut, self.feed, fire], before, after)
        self.assertEqual({(-1, 33): 61}, cuts)
        self.assertEqual(dict(initial=1, gathered=1, fed=1, campfire=1, remaining=0, columns=1), counts)
        for changed in (fire.replace('600', '0'), fire.replace('worker=b', 'worker=a'),
                        fire.replace('remaining=0', 'remaining=1'), fire.replace('held=0', 'held=1')):
            with self.assertRaises(ValueError):
                kelp.reconcile([self.cut, self.feed, changed], before, after)
        with self.assertRaises(ValueError):
            kelp.reconcile([self.cut, self.feed, fire, fire], before, after)
        with self.assertRaises(ValueError):
            kelp.reconcile([fire.replace('held=0', 'held=1')], {'b': (2, 1)}, {'b': (1, 0)})

    def test_kelp_for_food_still_needs_a_root_and_a_two_item_limit(self):
        first = self.cut.replace('Compost', 'Ration')
        second = first.replace('held=1', 'held=2')
        _, counts = kelp.reconcile([first, second], {'b': (0, 0)}, {'b': (2, 2)})
        self.assertEqual(2, counts['for_food'])
        self.assertEqual(counts['gathered'], counts['remaining'])
        with self.assertRaises(ValueError):
            kelp.reconcile([first.replace('root=true', 'root=false')], {'b': (0, 0)}, {'b': (1, 1)})
        with self.assertRaises(ValueError):
            kelp.reconcile([first.replace('held=1', 'held=3')], {'b': (2, 2)}, {'b': (3, 3)})

    def test_shared_campfire_needs_real_meals(self):
        invite = 'Founding meal invitation cook=a diner=b since=100 placed=2'
        first = 'Founding meal worker=b item=minecraft:dried_kelp hunger=0->45 remaining=1'
        second = first.replace('0->45 remaining=1', '45->90 remaining=0')
        crew = {'a', 'b', 'c'}
        self.assertEqual(dict(dried_initial=0, eaten=2, diners=1, dried_remaining=0),
                         kelp.meals([invite, first, second], crew, 0, 2, 0))
        self.assertEqual(0, kelp.meals([invite], crew, 0, 2, 2)['eaten'])
        self.assertEqual(1, kelp.meals([first], crew, 1, 1, 1)['eaten'])
        self.assertEqual({}, kelp.meals([], crew, 0, 0, 0))
        for events in ([invite], [first], [first, second, second], [first, second.replace('90', '91')],
                       [first, second.replace('worker=b', 'worker=d')]):
            with self.assertRaises(ValueError):
                kelp.meals(events, crew, 0, 2, 0)

    def test_cold_serving_requires_actual_consumption(self):
        line = 'Founding meal worker=b item=minecraft:dried_kelp hunger=37->82 remaining=0'
        stock = {'b': (0, 0)}
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / 'restart.log'
            for events, remaining, ok in [([line], 0, True), ([], 1, False), ([], 0, False),
                                          ([line], 1, False), ([line, line], 0, False)]:
                log.write_text('\n'.join(events), encoding='utf8')
                with patch.object(kelp, 'inventory', side_effect=[(stock, 1, {}), (stock, remaining, {})]):
                    if ok:
                        proof = kelp.audit(None, None, 'hall', {'b'}, log)
                        self.assertEqual((1, 1, 0), (proof['dried_initial'], proof['eaten'], proof['dried_remaining']))
                    else:
                        with self.assertRaises(ValueError):
                            kelp.audit(None, None, 'hall', {'b'}, log)

    def test_campfire_progress_uses_exact_slots(self):
        item = dict(Slot=2, id='minecraft:kelp', count=1)
        tag = dict(id='minecraft:campfire', Items=[item], CookingTimes=[0, 0, 57, 0],
                   CookingTotalTimes=[0, 0, 600, 0])
        self.assertEqual({2: 57}, kelp.cooking_slots(tag))
        for overrides in [dict(id='minecraft:chest'), dict(Items=[item, item]), dict(Items=[dict(item, count=2)]),
                          dict(Items=[dict(item, Slot=4)]), dict(CookingTimes=[10]), dict(CookingTimes=[0, 0, 600, 0]),
                          dict(CookingTotalTimes=[0, 0, 300, 0]), dict(Items=[dict(item, id='minecraft:salmon')])]:
            with self.assertRaises(ValueError):
                kelp.cooking_slots(dict(tag, **overrides))

    def test_cooking_checkpoint_requires_progress_and_matching_saved_fire(self):
        pos = 'BlockPos{x=-1, y=71, z=168}'
        fire = f'Founding campfire worker=b pos={pos} held=0 remaining=0 duration=600'
        stop = f'SURVIVAL cooking fire={pos} slots=1 steps=452'
        entry = dict(id='minecraft:campfire', x=-1, y=71, z=168, CookingTimes=[52, 0, 0, 0],
                     CookingTotalTimes=[600, 0, 0, 0], Items=[dict(id=kelp.KELP, Slot=0, count=1)])
        with tempfile.TemporaryDirectory() as tmp, patch.object(kelp, 'chunk', return_value=b'') as read, \
                patch.object(kelp, 'parse', return_value={'block_entities': [entry]}):
            world = Path(tmp)
            (world / 'region').mkdir()
            (world / 'region' / 'r.-1.0.mca').touch()
            log = world / 'restart.log'
            log.write_text(f'{fire}\n{stop}\n')
            self.assertEqual({'pos': [-1, 71, 168], 'elapsed': {'0': 52}},
                             kelp.verify_checkpoint(world, log, 445, 452))
            self.assertEqual(31 + 10 * 32, read.call_args.args[1])
            for text, lo, hi in [(stop, 445, 452), (f'{fire}\n{stop}\n{stop}', 445, 452),
                                 (f'{fire}\n{stop}', 452, 452), (f'{fire}\n{stop}', 445, 451),
                                 (f'{fire}\n{stop.replace("slots=1", "slots=2")}', 445, 452)]:
                log.write_text(text)
                with self.assertRaises(ValueError):
                    kelp.verify_checkpoint(world, log, lo, hi)
            log.write_text(f'{fire}\n{stop}\n')
            entry['CookingTimes'][0] = 12
            with self.assertRaises(ValueError):
                kelp.verify_checkpoint(world, log, 445, 452)

    def test_meal_survives_restart_without_being_counted_twice(self):
        fire = 'Founding campfire worker=b pos=BlockPos{x=125, y=71, z=168} held=0 remaining=0 duration=600'
        pos = (125, 71, 168)
        saved = {pos: {0: 57}}
        self.assertFalse(kelp.fire_inputs([fire + '0']))
        self.assertEqual((0, 1, 0), kelp.cooking_balance([fire], {}, saved))
        self.assertEqual((1, 1, 0), kelp.cooking_balance([], saved, {pos: {0: 102}}))
        self.assertEqual((1, 0, 1), kelp.cooking_balance([], saved, {}))
        stock = {'b': (0, 0)}
        _, counts = kelp.reconcile([], stock, stock, carried_cooked=1)
        self.assertNotIn('campfire', counts)
        for changed in [{pos: {1: 102}}, {pos: {0: 10}}, {(125, 71, 169): {0: 90}}, {pos: {0: 90, 1: 90}}]:
            with self.assertRaises(ValueError):
                kelp.cooking_balance([], saved, changed)
        with self.assertRaises(ValueError):
            kelp.cooking_balance([], {}, saved)
        with self.assertRaises(ValueError):
            kelp.meals([], {'b'}, 0, 1, 0)

    def test_cooking_stop_cannot_be_an_assisted_run(self):
        for option in (None, '--supply-lantern-iron', '--supply-rations', '--supply-flower-meal', '--check-seed-handoff'):
            argv = ['runner', '--stop-at-campfire']
            if option:
                argv.extend(['--continue-start', 'world', option])
            with patch.object(sys, 'argv', argv), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as exc:
                    suite.main()
                self.assertEqual(2, exc.exception.code)

    def test_invalid_kelp_traces(self):
        before = {'a': (2, 1), 'b': (0, 0)}
        after = {'a': (1, 0), 'b': (1, 1)}
        for bad in [self.cut.replace('root=true', 'root=false'), self.cut.replace('water=true', 'water=false'),
                    self.cut.replace('held=1', 'held=2'), self.cut.replace('worker=b', 'worker=c')]:
            with self.assertRaises(ValueError):
                kelp.reconcile([bad, self.feed], before, after)
        for bad in [self.feed.replace('stage=5', 'stage=7'), self.feed.replace('remaining=0', 'remaining=1'),
                    self.feed.replace('worker=a', 'worker=b'), self.feed.replace('held=1', 'held=0')]:
            with self.assertRaises(ValueError):
                kelp.reconcile([self.cut, bad], before, after)
        for events in [[], [self.cut, self.cut, self.feed], [self.cut, self.feed, self.feed], [self.feed]]:
            with self.assertRaises(ValueError):
                kelp.reconcile(events, before, after)
        with self.assertRaises(ValueError):
            kelp.reconcile([self.cut, self.feed], before, {'a': (1, 1), 'b': (1, 0)})

    def test_original_root_in_negative_region(self):
        def section(levels):
            # A 17-entry palette stores 12 five-bit indices in each long.
            palette = [{'Name': 'minecraft:water'}] * 16 + [{'Name': 'minecraft:kelp'}]
            words = [0] * 342
            for height in levels:
                word, offset = divmod(15 + 16 + 256 * (height % 16), 12)
                words[word] |= 16 << (5 * offset)
            return dict(sections=[dict(Y=3, block_states=dict(palette=palette, data=words))])

        with tempfile.TemporaryDirectory() as tmp:
            source, dest = (Path(tmp) / name for name in ('src', 'dest'))
            for world in (source, dest):
                (world / 'region').mkdir(parents=True)
                (world / 'region/r.-1.0.mca').write_bytes(world.name.encode())
            states = {b'src': section([57, 58, 59]), b'dest': section([57])}
            with patch.object(kelp, 'chunk', lambda stream, index: stream.read() if index == 95 else b''):
                kelp.check_roots(source, dest, {(-1, 33): 61}, states.__getitem__)
                states[b'dest'] = section([58])
                with self.assertRaisesRegex(ValueError, 'missing original kelp base'):
                    kelp.check_roots(source, dest, {(-1, 33): 61}, states.__getitem__)

    def test_only_complete_zlib_chunks(self):
        def stream(body, kind=2):
            header = bytes([0, 0, 1, 1]) + bytes(4092)
            return io.BytesIO(header + (len(body) + 1).to_bytes(4, 'big') + bytes([kind]) + body)

        payload = zlib.compress(b'kelp')
        self.assertEqual(b'kelp', kelp.chunk(stream(payload), 0))
        self.assertEqual(b'', kelp.chunk(stream(payload), 1))
        for bad in (stream(payload[:-1]), stream(payload, 1), stream(b'corrupt')):
            with self.assertRaises(ValueError):
                kelp.chunk(bad, 0)

    def test_kelp_replay_needs_matching_ordinary_progress(self):
        proof = dict(config=dict(start_copy='source'), phases=[dict(closed={})], source='before',
                     previous_result='PASS SURVIVAL RESTART world town hall 444/1153', previous_steps=444)
        current = ('world', Path('after'), [], 'PASS SURVIVAL RESTART world town hall 445/1153', 445, proof)
        for world, path, steps in [('other', 'before', 444), ('world', 'after', 444), ('world', 'before', 445)]:
            previous = (world, Path(path), [], proof['previous_result'], steps, {})
            with patch.object(suite, 'inspect_start', side_effect=[current, previous]):
                with self.assertRaisesRegex(ValueError, 'unrelated or non-progressing'):
                    suite.audit_kelp(Path('report.json'))

    def test_kelp_read_only_replay(self):
        with patch.object(sys, 'argv', ['runner', '--audit-kelp', 'report.json', '--case', 'regression']), \
                contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as exc:
                suite.main()
            self.assertEqual(2, exc.exception.code)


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

    def test_growth_failure_requires_matching_receipt_and_copies_only_world(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            case = Path(tmp) / 'acceptance' / 'source' / 'farm-growth'
            token, world = str(suite.uuid.uuid4()), str(suite.uuid.uuid4())
            source = case / 'game' / 'saves' / ('LumberAi-' + world)
            source.mkdir(parents=True)
            (source / 'level.dat').write_bytes(b'original')
            result = 'FAIL java.lang.AssertionError: construction stopped 448'
            proof = dict(status='FAIL', name='farm-growth', world_id=world,
                         phases=[dict(id=token, result=result)])
            report = case / 'report.json'
            report.write_text(json.dumps(proof), encoding='utf8')
            marker = case / 'game' / f'result-{token}.txt'
            marker.write_text('FAIL unrelated', encoding='utf8')
            dest = Path(tmp) / 'new'
            with self.assertRaises(ValueError):
                suite.copy_stalled_farm(report, dest, {})
            self.assertFalse(dest.exists())
            marker.write_text(result, encoding='utf8')
            record = {}
            self.assertEqual((world, source.name), suite.copy_stalled_farm(report, dest, record))
            self.assertFalse((dest / marker.name).exists())
            (dest / 'saves' / source.name / 'level.dat').write_bytes(b'changed')
            self.assertEqual(b'original', (source / 'level.dat').read_bytes())
            self.assertEqual(result, record['previous_result'])

    def test_harvest_retry_needs_matching_completed_farm_and_timeout(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            case = root / 'acceptance' / 'old' / 'farm-growth'
            token = str(suite.uuid.uuid4())
            source = case / 'game' / 'saves' / ('LumberAi-' + token)
            source.mkdir(parents=True)
            (source / 'level.dat').write_bytes(b'original')
            result = 'FAIL java.lang.AssertionError: natural growth timeout 55'
            report = case / 'report.json'
            phase = dict(id=token, result=result, tps=dict(restored=20))
            report.write_text(json.dumps(dict(name='farm-growth', status='FAIL', phases=[phase])), encoding='utf8')
            marker = case / 'game' / f'result-{token}.txt'
            dest = root / 'new'
            marker.write_text(result + '\nGROWTH tick=20 steps=934/952\n', encoding='utf8')
            with self.assertRaises(ValueError):
                suite.copy_growth(report, dest, {}, completed=False, harvest=True)
            marker.write_text(result + '\nGROWTH after roof buckets=14\nGROWTH tick=5000 steps=952/952\n',
                              encoding='utf8')
            with self.assertRaises(ValueError):
                suite.copy_stalled_farm(report, dest, {})
            self.assertFalse(dest.exists())
            self.assertEqual((token, source.name),
                             suite.copy_growth(report, dest, {}, completed=False, harvest=True))
            self.assertFalse((dest / 'growth-proof.txt').exists())
            self.assertEqual(b'original', (dest / 'saves' / source.name / 'level.dat').read_bytes())

    def test_completed_growth_reload_rejects_failures_and_mismatched_receipts(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            case = root / 'acceptance' / 'source' / 'farm-growth'
            token, world = str(suite.uuid.uuid4()), str(suite.uuid.uuid4())
            source = case / 'game' / 'saves' / ('LumberAi-' + world)
            source.mkdir(parents=True)
            (source / 'level.dat').write_bytes(b'original')
            result = 'PASS FARM-GROWTH RUN tick=90000 built=2000 replanted=56 wheat=128'
            phase = dict(stage='run', id=token, result=result, tps=dict(restored=20))
            proof = dict(status='FAIL', name='farm-growth', world_id=world, phases=[phase])
            report = case / 'report.json'
            report.write_text(json.dumps(proof), encoding='utf8')
            marker = case / 'game' / f'result-{token}.txt'
            receipt = result + '\n90000 GROWTH receipt farm=abcd wheat=128\n'
            marker.write_text(receipt, encoding='utf8')
            dest = root / 'new'
            with self.assertRaises(ValueError):
                suite.copy_growth(report, dest, {}, completed=True)
            proof['status'] = 'PASS'
            report.write_text(json.dumps(proof), encoding='utf8')
            with self.assertRaises(ValueError):
                suite.copy_stalled_farm(report, dest, {})
            for invalid in (result, receipt.replace('wheat=128', 'wheat=0')):
                marker.write_text(invalid, encoding='utf8')
                with self.assertRaises(ValueError):
                    suite.copy_growth(report, dest, {}, completed=True)
            self.assertFalse(dest.exists())
            marker.write_text(receipt, encoding='utf8')
            record = {}
            self.assertEqual((world, source.name), suite.copy_growth(report, dest, record, completed=True))
            self.assertEqual(receipt, (dest / 'growth-proof.txt').read_text(encoding='utf8'))
            self.assertEqual(world, record['world_id'])
            self.assertFalse((dest / marker.name).exists())
            (dest / 'saves' / source.name / 'level.dat').write_bytes(b'changed')
            self.assertEqual(b'original', (source / 'level.dat').read_bytes())

    def test_skipped_growth_preserves_checkpoint_for_retry(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            source = root / 'farm-growth' / 'report.json'
            with patch.object(sys, 'argv', ['runner', '--continue-growth', str(source), '--workers', '1']), \
                    patch.object(suite, 'memory_mb', return_value=1000), patch.object(suite, 'prepare'), \
                    patch.object(suite, 'client') as client:
                self.assertEqual(4, suite.main())
                client.assert_not_called()
            report = json.loads(next(root.glob('acceptance/*/report.json')).read_text(encoding='utf8'))
            job = report['results'][-1]
            self.assertEqual('SKIP', job['status'])
            self.assertEqual(str(source.resolve()), job['config']['stalled'])

    def test_tool_supply_requires_a_separate_construction_copy(self):
        with patch.object(sys, 'argv', ['runner', '--supply-hoe-planks']), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error:
                suite.main()
            self.assertEqual(2, error.exception.code)
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            source = Path(tmp) / 'farm-growth' / 'report.json'
            with patch.object(sys, 'argv', ['runner', '--continue-growth', str(source),
                                            '--supply-hoe-planks', '--workers', '1']), \
                    patch.object(suite, 'memory_mb', return_value=5000), patch.object(suite, 'prepare'), \
                    patch.object(suite, 'client') as client:
                self.assertEqual(0, suite.main())
                self.assertTrue(client.call_args.args[2]['hoe_planks'])
                self.assertNotIn('hoe_planks', suite.CASES['farm-growth'])

    def test_retry_keeps_growth_source_and_speed(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            report = root / 'report.json'
            source = root / 'accepted' / 'farm-growth' / 'report.json'
            report.write_text(json.dumps(dict(results=[dict(name='farm-growth', status='TIMEOUT',
                                                             config=dict(accepted=str(source)))])), encoding='utf8')
            with patch.object(sys, 'argv', ['runner', '--retry', str(report), '--workers', '1']), \
                    patch.object(suite, 'memory_mb', return_value=5000), patch.object(suite, 'prepare'), \
                    patch.object(suite, 'client') as client:
                self.assertEqual(0, suite.main())
            case = client.call_args.args[2]
            self.assertEqual(str(source.resolve()), case['accepted'])
            self.assertEqual(20, case['rate'])
            self.assertNotIn('stalled', case)

    def test_meal_stop_and_restart_keep_original_harvest_world(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'prepare/mods').mkdir(parents=True)
            launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
            (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
            world_id = str(suite.uuid.uuid4())
            world = 'LumberAi-' + world_id
            record = {}
            case = dict(scenario='farm-market', accepted='proof', heap_mb=1280, rate=20)

            def copy_world(path, game, result, *, completed):
                self.assertTrue(completed)
                src = game / 'saves' / world
                src.mkdir(parents=True)
                (src / 'level.dat').touch()
                return world_id, world

            def fake_client(cmd, log, deadline, game):
                token = record['phases'][-1]['id']
                args = log.with_suffix('.args').read_text()
                self.assertIn('-Dcivitas.resume=' + world_id, args)
                self.assertIn(world, args)
                if log.stem == 'stop':
                    self.assertNotIn('-Dcivitas.mealStop=', args)
                    receipt = 'PASS FARM-MARKET STOP restart fixture ready ' + token
                else:
                    self.assertIn('-Dcivitas.mealStop=' + record['phases'][0]['id'], args)
                    receipt = 'PASS FARM-MARKET RESTART ticks=600'
                log.write_text('TEST RATE target=20 actual=19.98 restored=20.0', encoding='utf8')
                (game / f'result-{token}.txt').write_text(receipt, encoding='utf8')

            with patch.object(suite, 'copy_growth', copy_world), patch.object(suite, 'run', fake_client):
                suite.client(root / 'farm-growth', time.monotonic() + 30, case, record)
            self.assertEqual(['stop', 'restart'], [ph['stage'] for ph in record['phases']])

    def test_linux_ram_constrained_by_cgroup(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            meminfo = root / 'meminfo'
            self.assertEqual(0, suite.linux_memory_mb(meminfo, root))
            meminfo.write_text('MemAvailable:   8388608 kB\n')
            (root / 'memory.max').write_text('max')
            self.assertEqual(8192, suite.linux_memory_mb(meminfo, root))
            (root / 'memory.max').write_text(str(4096 << 20))
            self.assertEqual(0, suite.linux_memory_mb(meminfo, root))
            (root / 'memory.current').write_text(str(2048 << 20))
            self.assertEqual(2048, suite.linux_memory_mb(meminfo, root))
            (root / 'memory.current').write_text(str(4096 << 20))
            self.assertEqual(1, suite.linux_memory_mb(meminfo, root))

    def test_resume_charter_validates_both_receipts_and_copies_only_survival(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            case = root / 'acceptance/old/survival-start'
            src = case / 'game'
            world, token = str(suite.uuid.uuid4()), str(suite.uuid.uuid4())
            save = src / 'saves' / ('SurvivalLoop-' + world)
            save.mkdir(parents=True)
            (save / 'level.dat').write_bytes(b'original')
            stop = f'PASS SURVIVAL STOP restart fixture ready {world} town hall 80/1153'
            result = f'PASS SURVIVAL RESTART {world} town hall 155/1153'
            tps = dict(target=20, restored=20)
            proof = dict(name='survival-start', status='PASS', config=suite.CASES['survival-start'],
                         phases=[dict(stage='stop', id=world, result=stop, tps=tps),
                                 dict(stage='restart', id=token, result=result, tps=tps)])
            report = case / 'report.json'
            report.write_text(json.dumps(proof))
            (src / f'watch-{world}.txt').write_text('fixture controls')
            (src / f'loop-{world}.txt').write_text('town hall')
            (src / f'founding-{world}.txt').write_text('town hall worker=9000\n80')
            (src / f'result-{world}.txt').write_text(stop)
            marker = src / f'result-{token}.txt'
            marker.write_text(result.replace(world, token))
            dest = root / 'new'
            with self.assertRaises(ValueError):
                suite.copy_start(report, dest, {})
            marker.write_text(result)
            (src / f'result-{world}.txt').write_text(stop.replace('hall', 'mill'))
            with self.assertRaises(ValueError):
                suite.copy_start(report, dest, {})
            self.assertFalse(dest.exists())
            for original, latest in ((stop.replace('/1153', '/1116'), result.replace('/1153', '/1116')),
                                     (stop, result.replace('/1153', '/1116')),
                                     (stop, result.replace('155/', '75/')),
                                     (stop.replace('80/', '85/'), result)):
                proof['phases'][0]['result'] = original
                proof['phases'][1]['result'] = latest
                report.write_text(json.dumps(proof))
                (src / f'result-{world}.txt').write_text(original)
                marker.write_text(latest)
                with self.assertRaisesRegex(ValueError, 'v27'):
                    suite.copy_start(report, dest, {})
                self.assertFalse(dest.exists())
            proof['phases'][0]['result'] = stop
            proof['phases'][1]['result'] = result
            report.write_text(json.dumps(proof))
            marker.write_text(result)
            (src / f'result-{world}.txt').write_text(stop)
            record = {}
            approved = proof['config']
            proof['config'] = dict(approved, flower_meal=True)
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'accepted charter'):
                suite.copy_start(report, dest, record)
            proof['config'] = dict(approved, rations=True)
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'accepted charter'):
                suite.copy_start(report, dest, record)
            proof['config'] = dict(approved, seed_handoff=True)
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'accepted charter'):
                suite.copy_start(report, dest, record)
            proof['config'] = approved
            report.write_text(json.dumps(proof))
            receipt = src / f'ration-delivery-{token}.txt'
            receipt.write_text('controlled bread')
            with self.assertRaisesRegex(ValueError, 'supplied charter'):
                suite.copy_start(report, dest, record)
            receipt.unlink()
            receipt = src / f'seed-handoff-{token}.txt'
            receipt.write_text('controlled')
            with self.assertRaisesRegex(ValueError, 'supplied charter'):
                suite.copy_start(report, dest, record)
            receipt.unlink()
            receipt = src / f'flower-delivery-{token}.txt'
            receipt.write_text('bone meal')
            with self.assertRaisesRegex(ValueError, 'supplied charter'):
                suite.copy_start(report, dest, record)
            receipt.unlink()
            self.assertEqual((world, save.name), suite.copy_start(report, dest, record))
            self.assertEqual(155, record['previous_steps'])
            self.assertFalse((dest / marker.name).exists())
            self.assertFalse((dest / f'watch-{world}.txt').exists())
            (dest / 'saves' / save.name / 'level.dat').write_bytes(b'new')
            self.assertEqual(b'original', (save / 'level.dat').read_bytes())

            for count in (154, 1153):
                proof['phases'][1]['closed'] = dict(steps=count)
                report.write_text(json.dumps(proof))
                with self.assertRaisesRegex(ValueError, 'unfinished closed charter'):
                    suite.copy_start(report, root / 'next', {})
            proof['phases'][1]['closed'] = dict(steps=159)
            report.write_text(json.dumps(proof))
            suite.copy_start(report, root / 'next', record)
            self.assertEqual(159, record['previous_steps'])

    def test_closed_charter_requires_unique_matching_ledger_after_exit(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            world = str(suite.uuid.uuid4())
            ok = f'CHARTER SAVED {world} steps=155 residents=3 treasury=0 wages=0 grant=-1'
            launch = dict(java='java', auditCp='libs')

            def audit(output, failure=False):
                def fake_run(cmd, log, deadline, game):
                    self.assertIn('com.civitas.FoundingSaveAudit', Path(cmd[1][1:]).read_text())
                    log.write_text(output)
                    if failure:
                        raise RuntimeError('exit 1')

                with patch.object(suite, 'run', fake_run):
                    return suite.check_closed_charter(launch, root, root, root, 30, 'restart', world, 151)

            self.assertEqual(155, audit(ok)['steps'])
            self.assertEqual(500000, audit(ok.replace('steps=155', 'steps=1153').replace('treasury=0', 'treasury=498800')
                                           .replace('wages=0', 'wages=1200').replace('grant=-1', 'grant=500000'))['grant'])
            for line in ('', ok + '\n' + ok, ok.replace(world, 'foreign'), ok.replace('steps=155', 'steps=150'),
                         ok.replace('residents=3', 'residents=2'), ok.replace('wages=0', 'wages=1200'),
                         ok.replace('grant=-1', 'grant=500000'), ok.replace('steps=155', 'steps=1153')):
                with self.subTest(line=line), self.assertRaises(ValueError):
                    audit(line)
            with self.assertRaisesRegex(ValueError, 'crew changed'):
                audit('java.lang.AssertionError: crew changed before save', True)

    def test_charter_retry_keeps_ticks_rate_and_copy(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            source = root / 'acceptance/old/survival-start/report.json'
            report = root / 'report.json'
            cfg = dict(start_copy=str(source), rate=120, ticks=9200)
            report.write_text(json.dumps(dict(results=[dict(name='survival-start', status='FAIL', config=cfg)])))
            with patch.object(sys, 'argv', ['runner', '--retry', str(report), '--workers', '1']), \
                    patch.object(suite, 'memory_mb', return_value=5000), patch.object(suite, 'prepare'), \
                    patch.object(suite, 'client') as client:
                self.assertEqual(0, suite.main())
            case = client.call_args.args[2]
            self.assertEqual((str(source.resolve()), 120, 9200),
                             (case['start_copy'], case['rate'], case['ticks']))
            self.assertNotIn('start_copy', suite.CASES['survival-start'])

    def test_survival_start_uses_new_charter_world_and_rejects_foreign_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'prepare/mods').mkdir(parents=True)
            launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
            (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
            record = {}
            case = dict(suite.CASES['survival-start'], heap_mb=1280)

            def fake_client(cmd, log, deadline, game):
                token = record['phases'][-1]['id']
                first = record['phases'][0]['id']
                args = Path(cmd[1][1:]).read_text(encoding='ascii', errors='replace')
                self.assertIn('-Dcivitas.survivalStart=true', args)
                self.assertNotIn('flowerDelivery', args)
                self.assertNotIn(suite.WORLD, args)
                if log.stem == 'stop':
                    self.assertNotIn('--quickPlaySingleplayer', args)
                    save = game / 'saves' / ('SurvivalLoop-' + first)
                    save.mkdir(parents=True)
                    (save / 'level.dat').touch()
                    result = 'PASS SURVIVAL STOP restart fixture ready ' + token + ' town hall 80/1153'
                else:
                    self.assertIn('SurvivalLoop-' + first, args)
                    result = 'PASS SURVIVAL RESTART wrong-world identity'
                log.write_text('TEST RATE target=20 actual=19.9 restored=20\n', encoding='utf8')
                (game / f'result-{token}.txt').write_text(result, encoding='utf8')

            with patch.object(suite, 'run', fake_client), patch.object(suite, 'check_closed_charter',
                    return_value={'steps': 80}), self.assertRaisesRegex(ValueError, 'wrong-world'):
                suite.client(root / 'survival-start', time.monotonic() + 30, case, record)

    def test_after_lantern_cannot_enable_another_delivery(self):
        # Observation may use 120 TPS; combining after-lantern with other supply modes still fails.
        for flags in ([],
                      *(['--continue-start', 'prior.json', flag] for flag in (
                          '--supply-lantern-iron', '--supply-rations', '--supply-flower-meal',
                          '--check-seed-handoff', '--stop-at-campfire'))):
            with patch.object(sys, 'argv', ['runner', '--after-lantern', *flags]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_retained_lantern_history_never_becomes_unassisted(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
            root = Path(tmp)
            case = root / 'acceptance' / 'carried' / 'survival-start'
            src = case / 'game'
            world, run, delivery = (str(suite.uuid.uuid4()) for _ in range(3))
            save = src / 'saves' / ('SurvivalLoop-' + world)
            save.mkdir(parents=True)
            (save / 'level.dat').write_bytes(b'original')
            line = f'{world} town hall {delivery} 490'
            marker = src / f'lantern-delivery-{delivery}.txt'
            marker.write_text(line)
            stop = f'PASS SURVIVAL STOP restart fixture ready {world} town hall 80/1153'
            result = f'PASS SURVIVAL RESTART {world} town hall 495/1153'
            (src / f'result-{world}.txt').write_text(stop)
            (src / f'result-{run}.txt').write_text(result)
            (src / f'loop-{world}.txt').write_text('town hall')
            (src / f'founding-{world}.txt').write_text('town hall workers\n80')
            log = case / 'restart.log'
            log.write_text('no supply')
            cfg = dict(scenario='survival-loop', rate=20, start_copy='earlier', after_lantern=True)
            phase = dict(id=run, stage='restart', result=result, tps=dict(target=20, actual=20, restored=20),
                         closed=dict(steps=496, residents=3, treasury=0, wages=0, grant=-1))
            proof = dict(name='survival-start', status='PASS', config=cfg, world_id=world, previous_steps=494,
                         phases=[phase], external_raw_iron=1, lantern_receipt=line)
            path = case / 'report.json'
            path.write_text(json.dumps(proof))
            with self.assertRaises(ValueError):
                suite.inspect_start(path)
            record, dest = {}, root / 'new'
            suite.copy_start(path, dest, record, after_lantern=True)
            self.assertEqual((496, 1, line), (record['previous_steps'], record['external_raw_iron'],
                                           (dest / marker.name).read_text()))
            for wrong in (line.replace('hall', 'other'), line.replace('490', '497'), ''):
                marker.write_text(wrong)
                with self.assertRaises(ValueError):
                    suite.inspect_start(path, after_lantern=True)
            marker.write_text(line)
            log.write_text('LANTERN offered raw=1')
            with self.assertRaises(ValueError):
                suite.inspect_start(path, after_lantern=True)
            log.write_text('')
            for change in (dict(external_raw_iron=0), dict(previous_steps=496), dict(status='FAIL')):
                path.write_text(json.dumps(dict(proof, **change)))
                with self.assertRaises(ValueError):
                    suite.inspect_start(path, after_lantern=True)

    def test_lantern_requires_separate_normal_speed_copy(self):
        for flags in ([], ['--continue-start', 'prior.json', '--start-rate', '120'],
                      ['--continue-start', 'prior.json', '--supply-rations'],
                      ['--continue-start', 'prior.json', '--check-seed-handoff'],
                      ['--continue-start', 'prior.json', '--supply-flower-meal']):
            with patch.object(sys, 'argv', ['runner', '--supply-lantern-iron', *flags]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_lantern_requires_same_furnace_and_single_delivery(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'client.log'
            with self.assertRaisesRegex(ValueError, 'lantern timeout'):
                suite.check_lantern(game, {}, {'result': 'FAIL SURVIVAL lantern timeout'}, 'w', 'd', log)
            (game / 'lantern-delivery-d.txt').write_text('w town hall d 490')
            first = dict(stage='delivery', id='d', tps={'actual': 20}, result='PASS LANTERN DELIVERY w d 490/1153')
            record = dict(previous_steps=490, previous_result='PASS SURVIVAL RESTART w town hall 490/1153', phases=[first])
            kiln = 'BlockPos{x=1, y=2, z=3}'
            offer = f'铁锭或粗铁 ×1（制作灯笼）\nLANTERN offered raw=1 box=b\nIron loaded {kiln} input=1\n'
            pending = f'LANTERN pending raw=1 kiln={kiln} restart='
            log.write_text(offer + pending + 'false', encoding='utf8')
            suite.check_lantern(game, record, first, 'w', 'd', log)
            second = dict(stage='restart', id='r', tps={'actual': 20}, result='PASS LANTERN RESTART w d 491/1153')
            cooked = (f'{pending}true\nIron collected {kiln} minecraft:iron_ingot count=1\n'
                      'SURVIVAL lantern confirmed reply\n')
            log.write_text(cooked, encoding='utf8')
            suite.check_lantern(game, record, second, 'w', 'd', log)
            repeated = '铁锭或粗铁 ×1（制作灯笼）\n'
            log.write_text(offer + repeated + pending + 'false', encoding='utf8')
            suite.check_lantern(game, record, first, 'w', 'd', log)  # historical receipt
            record['config'] = dict(single_lantern_request=True)
            with self.assertRaisesRegex(ValueError, 'repeated lantern request'):
                suite.check_lantern(game, record, first, 'w', 'd', log)
            log.write_text(offer + pending + 'false', encoding='utf8')
            suite.check_lantern(game, record, first, 'w', 'd', log)
            log.write_text(repeated + cooked, encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'repeated lantern request'):
                suite.check_lantern(game, record, second, 'w', 'd', log)
            log.write_text(cooked + repeated, encoding='utf8')
            suite.check_lantern(game, record, second, 'w', 'd', log)
            for invalid in (offer + cooked, cooked.replace('x=1', 'x=2'), cooked.replace('count=1', 'count=2'),
                            cooked + 'Iron collected again', cooked.replace('restart=true', 'restart=false'),
                            cooked + 'SURVIVAL lantern confirmed duplicate', cooked.replace('lantern confirmed', 'other')):
                log.write_text(invalid, encoding='utf8')
                with self.assertRaises(ValueError):
                    suite.check_lantern(game, record, second, 'w', 'd', log)

    def test_gbk_lantern_delivery_log_still_passes_and_missing_request_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'delivery.log'
            (game / 'lantern-delivery-d.txt').write_text('w town hall d 490')
            first = dict(stage='delivery', id='d', tps={'actual': 20}, result='PASS LANTERN DELIVERY w d 490/1153')
            record = dict(previous_steps=490, previous_result='PASS SURVIVAL RESTART w town hall 490/1153', phases=[first])
            kiln = 'BlockPos{x=1, y=2, z=3}'
            offer = f'铁锭或粗铁 ×1（制作灯笼）\nLANTERN offered raw=1 box=b\nIron loaded {kiln} input=1\n'
            pending = f'LANTERN pending raw=1 kiln={kiln} restart='
            text = offer + pending + 'false'
            # Windows console logs are GBK, never valid UTF-8, so this exercises the fallback decoder.
            log.write_bytes(text.encode('gbk'))
            with self.assertRaises(UnicodeDecodeError):
                log.read_bytes().decode('utf8')
            self.assertEqual(text, suite.log_text(log))
            suite.check_lantern(game, record, first, 'w', 'd', log)
            self.assertEqual(kiln, first['lantern_kiln'])
            # Negative control: a GBK log without the Chinese request line must still fail.
            missing = f'已保存世界\nLANTERN offered raw=1 box=b\nIron loaded {kiln} input=1\n{pending}false'
            log.write_bytes(missing.encode('gbk'))
            with self.assertRaisesRegex(ValueError, 'missing requested iron'):
                suite.check_lantern(game, record, first, 'w', 'd', log)

    def test_food_supply_requires_a_separate_charter_copy(self):
        for flags in ([], ['--continue-start', 'prior.json', '--supply-flower-meal'],
                      ['--continue-start', 'prior.json', '--check-seed-handoff']):
            with patch.object(sys, 'argv', ['runner', '--supply-rations', *flags]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_hall_meals_are_isolated_and_run_at_normal_speed(self):
        base = ['--continue-start', 'prior.json']
        for args in [[], base + ['--start-rate', '120'], *(base + [x] for x in (
                '--after-lantern', '--after-nuggets', '--supply-lantern-iron', '--supply-lantern-nuggets',
                '--supply-next-lantern', '--supply-rations', '--supply-flower-meal', '--check-seed-handoff',
                '--stop-at-campfire', '--stop-at-glass'))]:
            with self.subTest(args=args), patch.object(sys, 'argv', ['runner', '--check-hall-meals', *args]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_immediate_meal_restart_is_distinct_from_migration_deadline(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'stage.log'
            log.write_text('')
            line = 'w town hall d 5 177435'
            (game / 'ration-delivery-d.txt').write_text(line)
            stamp = dict(config={'hall_meals': True}, previous_steps=631, ration_receipt=line,
                         previous_result='PASS SURVIVAL RESTART w town hall 631/1153')
            stage = dict(id='r', stage='restart',
                         result='PASS MEALS RESTART w d bread=5 stored=0 deadline=177435 day=128500 631/1153')
            suite.check_rations(game, stamp, stage, 'w', 'd', log)
            for old, new in [('MEALS', 'RATIONS'), ('128500', '177435'), ('128500', '177436'),
                             ('stored=0', 'stored=1'), ('bread=5', 'bread=4')]:
                with self.subTest(new=new), self.assertRaises(ValueError):
                    bad = dict(stage, result=stage['result'].replace(old, new))
                    suite.check_rations(game, stamp, bad, 'w', 'd', log)
            stamp['config'] = {'rations': True}
            with self.assertRaises(ValueError):
                suite.check_rations(game, stamp, stage, 'w', 'd', log)

    def test_short_meal_check_needs_same_site_all_receipts_and_fed_workers(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp) / 'game'
            game.mkdir()
            log = game.parent / 'restart.log'
            files = [game.parent / (name + '.txt') for name in
                     ('lantern-delivery-a', 'nugget-delivery-b', 'nugget-delivery-c', 'result-w', 'loop-w', 'founding-w')]
            for p in files:
                p.write_text(p.stem)
                (game / p.name).write_text(p.stem)
            (game / 'ration-delivery-d.txt').write_text('w town hall d 5 177435')
            stamp = dict(config={'start_copy': 'prior.json'}, world_id='w', source='save', previous_result='previous',
                         previous_steps=631, phases=[dict(ration_day=127000)])
            phase = dict(stage='restart', ration_day=128500, ration_steps=631, closed={'steps': 631})
            row = 'MEALS verified day=128500 steps=631 remaining=0 hunger=[80, 71, 89]'

            def check(text):
                log.write_text(text)
                with patch.object(suite, 'inspect_start', return_value=('w', 'save', files, 'previous', 631, {})):
                    suite.check_meal_copy(game, stamp, phase, log)

            check(row)
            self.assertEqual(phase['meal_hunger'], [80, 71, 89])
            for bad in ('', row * 2, row.replace('71,', '69,'), row.replace('631', '632'),
                        row.replace('128500', '128499'), row + ' NUGGETS offered', row + ' SURVIVAL ration request'):
                with self.subTest(bad=bad), self.assertRaises(ValueError):
                    check(bad)
            for p in files:
                (game / p.name).write_text('changed')
                with self.assertRaises(ValueError):
                    check(row)
                (game / p.name).write_text(p.stem)

    def test_split_hall_meal_waits_for_revised_count_and_receipt_after_last_bite(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'delivery.log'
            (game / 'ration-delivery-d.txt').write_text('w town hall d 3 500')
            (game / 'founding-w.txt').write_text('town hall a=1 b=1 c=1')
            stamp = dict(config={'hall_meals': True, 'split_meals': True}, previous_steps=632,
                         previous_result='PASS SURVIVAL RESTART w town hall 632/1153')
            stage = dict(id='d', stage='delivery',
                         result='PASS MEALS DELIVERY w d bread=3 stored=0 deadline=500 day=320 632/1153')
            rows = ['SURVIVAL ration request 请将面包×3 放入市政厅工地箱 (-4, 65, 10)',
                    'RATIONS first bread=1 requested=3 deadline=500 day=101 box=BlockPos{x=-4, y=65, z=10}',
                    'Founding ration worker=a hall=hall hunger=1->46 remaining=0',
                    'SURVIVAL ration request 以下为还需补送的数量。请将面包×2 放入市政厅工地箱 (-4, 65, 10)',
                    'RATIONS offered bread=2 deadline=500 day=200 box=BlockPos{x=-4, y=65, z=10}',
                    'Founding ration worker=b hall=hall hunger=55->100 remaining=1',
                    'Founding ration worker=a hall=hall hunger=46->91 remaining=0',
                    'SURVIVAL ration confirmed [Civitas] 开工口粮已补齐，市政厅工地箱 (-4, 65, 10) 还剩面包×0。']
            def check(lines):
                log.write_text('\n'.join(lines), encoding='utf8')
                suite.check_rations(game, stamp, stage, 'w', 'd', log)
            check(rows)
            for cut in range(len(rows)):
                with self.subTest(remove=cut), self.assertRaises(ValueError):
                    check(rows[:cut] + rows[cut + 1:])
                with self.subTest(repeat=cut), self.assertRaises(ValueError):
                    check(rows[:cut + 1] + rows[cut:])
            for i, old, new in [(0, '×3', '×4'), (1, 'x=-4', 'x=-5'), (2, 'remaining=0', 'remaining=2'),
                                (3, '×2', '×3'), (4, 'bread=2', 'bread=3'), (7, '×0', '×1')]:
                with self.subTest(index=i), self.assertRaises(ValueError):
                    check(rows[:i] + [rows[i].replace(old, new)] + rows[i+1:])
            for i in (1, 2, 3, 6):
                with self.subTest(swap=i), self.assertRaises(ValueError):
                    check(rows[:i] + [rows[i+1], rows[i]] + rows[i+2:])
            log.write_text(rows[-1], encoding='utf8')
            after = dict(id='r', stage='restart', result=stage['result'].replace('DELIVERY', 'RESTART'))
            with self.assertRaises(ValueError):
                suite.check_rations(game, stamp, after, 'w', 'd', log)

    def test_rations_require_actual_consumption_before_deadline_and_reload_after(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'stage.log'
            marker = game / 'ration-delivery-d.txt'
            (game / 'founding-w.txt').write_text('town hall a=12000 b=18000 c=19000\n75')
            marker.write_text('w town hall d 2 82617')
            stamp = dict(previous_steps=440, previous_result='PASS SURVIVAL RESTART w town hall 440/1153')
            stage = dict(id='d', stage='delivery',
                         result='PASS RATIONS DELIVERY w d bread=2 stored=0 deadline=82617 day=80100 440/1153')
            start = ('SURVIVAL ration request 请将面包×2 放入市政厅工地箱 (-4, 65, 10)\n'
                     'RATIONS offered bread=2 deadline=82617 day=79855 box=BlockPos{x=-4, y=65, z=10}\n')
            one = 'Founding ration worker=a hall=hall hunger=0->45 remaining=1\n'
            two = 'Founding ration worker=a hall=hall hunger=45->90 remaining=0\n'
            for bad in [start + one, start + one + two + two, start + start + one + two,
                        start.replace('×2', '×5') + one + two, start.replace('x=-4', 'x=4') + one + two,
                        one + start + two,
                        start + one + two.replace('90', '100'), start + two + one,
                        start + one + two.replace('hall=hall', 'hall=shop'),
                        start + one + two.replace('worker=a', 'worker=x')]:
                log.write_text(bad, encoding='utf8')
                with self.assertRaises(ValueError):
                    suite.check_rations(game, stamp, stage, 'w', 'd', log)
            log.write_text(start + one + two, encoding='utf8')
            suite.check_rations(game, stamp, stage, 'w', 'd', log)
            self.assertEqual(80100, stage['ration_day'])
            after = dict(id='r', stage='restart',
                         result='PASS RATIONS RESTART w d bread=2 stored=0 deadline=82617 day=83200 440/1153')
            with self.assertRaises(ValueError):
                suite.check_rations(game, stamp, after, 'w', 'd', log)
            log.write_text('')
            for old, new in [('83200', '82617'), ('440', '439'), ('bread=2', 'bread=1'),
                             ('stored=0', 'stored=1'), (' w d ', ' w x ')]:
                bad = dict(after, result=after['result'].replace(old, new))
                with self.assertRaises(ValueError):
                    suite.check_rations(game, stamp, bad, 'w', 'd', log)
            suite.check_rations(game, stamp, after, 'w', 'd', log)
            marker.write_text('w town other d 2 82617')
            with self.assertRaises(ValueError):
                suite.check_rations(game, stamp, after, 'w', 'd', log)

    def test_gbk_rations_delivery_log_still_passes_and_missing_request_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            log = game / 'delivery.log'
            (game / 'founding-w.txt').write_text('town hall a=12000 b=18000 c=19000\n75')
            (game / 'ration-delivery-d.txt').write_text('w town hall d 2 82617')
            stamp = dict(previous_steps=440, previous_result='PASS SURVIVAL RESTART w town hall 440/1153')
            stage = dict(id='d', stage='delivery',
                         result='PASS RATIONS DELIVERY w d bread=2 stored=0 deadline=82617 day=80100 440/1153')
            start = ('SURVIVAL ration request 请将面包×2 放入市政厅工地箱 (-4, 65, 10)\n'
                     'RATIONS offered bread=2 deadline=82617 day=79855 box=BlockPos{x=-4, y=65, z=10}\n')
            one = 'Founding ration worker=a hall=hall hunger=0->45 remaining=1\n'
            two = 'Founding ration worker=a hall=hall hunger=45->90 remaining=0\n'
            text = start + one + two
            # Windows console logs are GBK, never valid UTF-8, so this exercises the fallback decoder.
            log.write_bytes(text.encode('gbk'))
            with self.assertRaises(UnicodeDecodeError):
                log.read_bytes().decode('utf8')
            self.assertEqual(text, suite.log_text(log))
            suite.check_rations(game, stamp, stage, 'w', 'd', log)
            self.assertEqual(80100, stage['ration_day'])
            # Negative control: a GBK log with a missing or mismatched Chinese request still fails.
            for broken in ('已保存世界\n' + start.splitlines(True)[1] + one + two,
                           start.replace('×2', '×5') + one + two):
                log.write_bytes(broken.encode('gbk'))
                with self.assertRaisesRegex(ValueError, 'missing or mismatched ration request'):
                    suite.check_rations(game, stamp, stage, 'w', 'd', log)

    def test_seed_trial_requires_an_independent_copy(self):
        for flags in [[], ['--continue-start', 'prior.json', '--supply-flower-meal']]:
            with patch.object(sys, 'argv', ['runner', '--check-seed-handoff', *flags]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_seed_trial_requires_exact_carrier_to_compost_chain(self):
        with tempfile.TemporaryDirectory() as tmp:
            game = Path(tmp)
            record = dict(previous_result='PASS SURVIVAL RESTART world town hall 438/1153')
            receipt = game / 'seed-handoff-trial.txt'
            log = game / 'restart.log'
            for initial in (2, 4, 9):
                batch = initial - 1
                line = f'world town hall donor grower {initial}'
                receipt.write_text(line)
                events = [f'SEED trial {line} step=438',
                          f'Seed deposit worker=donor count={batch} retained=1',
                          f'Seed pickup worker=grower count={batch} held={batch + 1}']
                events += [f'Compost fed seed worker=grower stage=3 held={n} reserve=1'
                           for n in range(batch, 0, -1)]
                result = f'PASS SEED world trial sent=25 picked=60 fed={batch} retained=1+1 stored=0 crops=3'
                phase = dict(id='trial', result=result)
                log.write_text('\n'.join(events))
                suite.check_seed_handoff(game, record, phase, 'world', log)
                self.assertEqual(batch, record['seed_transfer']['consumed'])
                self.assertEqual(initial, record['seed_transfer']['initial'])
                for bad in (events[:-1], events + events[1:2], events[:1] + events[2:],
                            events[:-1] + [events[-1].replace('reserve=1', 'reserve=0')],
                            events[:-1] + [events[-1].replace('worker=grower', 'worker=donor')]):
                    log.write_text('\n'.join(bad))
                    with self.assertRaises(ValueError):
                        suite.check_seed_handoff(game, record, phase, 'world', log)
                log.write_text('\n'.join(events))
                for bad in [result.replace('picked=60', 'picked=24'), result.replace('crops=3', 'crops=2')]:
                    with self.assertRaises(ValueError):
                        suite.check_seed_handoff(game, record, dict(phase, result=bad), 'world', log)
                receipt.write_text(line + '\n' + line)
                with self.assertRaises(ValueError):
                    suite.check_seed_handoff(game, record, phase, 'world', log)

    def test_flower_supply_requires_a_normal_speed_copy(self):
        for flags in [[], ['--continue-start', 'prior.json', '--start-rate', '120']]:
            with patch.object(sys, 'argv', ['runner', '--supply-flower-meal', *flags]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                suite.main()

    def test_flower_delivery_is_one_shot_and_reloads_same_world(self):
        for fault in ('', 'missing', 'changed', 'foreign', 'lost', 'extra', 'rollback', 'wrong-site', 'early', 'truncated'):
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root / 'prepare/mods').mkdir(parents=True)
                launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
                (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
                record = {}
                case = dict(suite.CASES['survival-start'], start_copy='unassisted', heap_mb=1280,
                            ticks=3200, flower_meal=True)
                world = '368ba758-e7e0-408e-9456-53a80da5b3c2'

                def fake_copy(path, game, stamp, *, after_lantern, after_nuggets, after_hall=False):
                    self.assertFalse(after_lantern)
                    self.assertFalse(after_nuggets)
                    self.assertFalse(after_hall)
                    save = game / 'saves' / ('SurvivalLoop-' + world)
                    save.mkdir(parents=True)
                    (save / 'level.dat').touch()
                    stamp.update(previous_steps=444,
                                 previous_result=f'PASS SURVIVAL RESTART {world} town hall 444/1153')
                    return world, save.name

                def fake_client(cmd, log, deadline, game):
                    token = record['phases'][-1]['id']
                    delivery = record['phases'][0]['id']
                    args = Path(cmd[1][1:]).read_text(encoding='ascii', errors='replace')
                    self.assertIn('-Dcivitas.resume=' + world, args)
                    self.assertIn('-Dcivitas.flowerDelivery=' + delivery, args)
                    duration = '3200' if log.stem == 'delivery' else '1200'
                    self.assertIn('-Dcivitas.startTicks=' + duration, args)
                    receipt = game / f'flower-delivery-{delivery}.txt'
                    if log.stem == 'delivery' and fault != 'missing':
                        receipt.write_text(f'{world} town hall {delivery} minecraft:dandelion 444 minecraft:bone_meal 1')
                    if log.stem == 'restart' and fault == 'changed':
                        receipt.write_text('repeated')
                    run = 'other' if fault == 'foreign' else delivery
                    if fault == 'wrong-site':
                        receipt.write_text(f'{world} town other {delivery} minecraft:dandelion 444 minecraft:bone_meal 1')
                    site = 'other' if fault == 'wrong-site' else 'hall'
                    end = 444 if fault == 'early' else 445 if fault == 'rollback' and log.stem == 'restart' else 446
                    held = 0 if fault == 'lost' else 2 if fault == 'extra' else 1
                    result = f'PASS FLOWER {log.stem.upper()} {world} {run} town {site} 444->{end}'
                    if fault != 'truncated':
                        result += f' meal=1 minecraft:dandelion=1+{held}+0'
                    log.write_text('TEST RATE target=20 actual=19.9 restored=20\n', encoding='utf8')
                    (game / f'result-{token}.txt').write_text(result, encoding='utf8')

                with patch.object(suite, 'run', fake_client), patch.object(suite, 'copy_start', fake_copy), \
                        patch.object(suite, 'check_closed_charter', return_value={'steps': 446}), \
                        (self.assertRaises(ValueError) if fault else contextlib.nullcontext()):
                    suite.client(root / 'survival-start', time.monotonic() + 30, case, record)
                    self.assertEqual(['delivery', 'restart'], [p['stage'] for p in record['phases']])

    def test_shop_wall_copy_matches_receipts_and_keeps_world_on_both_launches(self):
        for kind, (end, total, wood, stone) in suite.SHOP_FLOORS.items():
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as tmp, patch.object(suite, 'BUILD', Path(tmp)):
                root = Path(tmp) / 'acceptance'
                name = f'shop-{kind}-ground'
                scenario = f'shop-{kind}-walls'
                src = root / 'base' / name
                first, second = '221f8c31-cdcd-449f-b738-dd948a047396', '7dcbc25f-ae1e-46f5-ab18-9285fddd30eb'
                world = 'ShopBuild-' + first
                save = src / 'game/saves' / world
                save.mkdir(parents=True)
                (save / 'level.dat').write_bytes(b'floor')
                (save / 'session.lock').touch()
                (src / 'game/stop-shop.txt').touch()
                ticket = src / 'game/shop-proof.txt'
                ticket.write_text(f'{first} {second} {first} 123 {wood} {end-2} {kind} {stone} 0 0 0')
                report = src / 'report.json'
                stop = f'PASS SHOP-BUILD STOP restart fixture ready {first} {kind}-ground pop=8 steps={end-2}/{total} boards={wood}={wood-2}+2+0+0 cobble={stone}={stone}+0+0 treasury=10'
                restart = f'PASS SHOP-BUILD RESTART {first} {kind}-ground pop=8 steps={end}/{total} boards={wood}={wood}+0+0+0 cobble={stone}={stone}+0+0 treasury=10'
                a = dict(id=first, stage='stop', result=stop, tps=dict(target=120, actual=95, restored=20))
                b = dict(id=second, stage='restart', result=restart, tps=dict(target=20, actual=20, restored=20))
                proof = dict(name=name, config=dict(scenario=name), status='PASS', phases=[a, b])
                for token, result in [(first, stop), (second, restart)]:
                    (src / f'game/result-{token}.txt').write_text(result)
                for change in [dict(status='FAIL'), dict(name='shop-market'),
                               dict(phases=[a, dict(b, result=restart.replace(first, second))]),
                               dict(phases=[a, dict(b, tps=dict(target=20, actual=16, restored=20))])]:
                    report.write_text(json.dumps(dict(proof, **change)))
                    with self.assertRaises(ValueError):
                        suite.copy_shop(report, kind, root / 'rejected', {})
                report.write_text(json.dumps(proof))
                with self.assertRaises(ValueError):
                    suite.copy_shop(report, 'bakery' if kind == 'market' else 'market', root / 'wrong', {})
                (root / 'prepare/mods').mkdir(parents=True)
                launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
                (root / 'prepare/launch.json').write_text(json.dumps(launch))
                record = {}

                def fake_client(cmd, log, deadline, game):
                    token = record['phases'][-1]['id']
                    args = Path(cmd[1][1:]).read_text(encoding='ascii', errors='replace')
                    self.assertIn('-Dcivitas.shopFloor=' + first, args)
                    self.assertIn('--quickPlaySingleplayer', args)
                    self.assertIn(world, args)
                    self.assertFalse((game / 'stop-shop.txt').exists())
                    self.assertFalse((game / 'saves' / world / 'session.lock').exists())
                    file = game / 'saves' / world / 'level.dat'
                    wall = record['phases'][0]['id']
                    if log.stem == 'stop':
                        self.assertEqual(file.read_bytes(), b'floor')
                        file.write_bytes(b'wall')
                        result = f'PASS SHOP-WALLS STOP restart fixture ready {wall} {kind}-walls ok'
                        rate = 120
                    else:
                        self.assertEqual(file.read_bytes(), b'wall')
                        self.assertIn('-Dcivitas.resume=' + wall, args)
                        result = f'PASS SHOP-WALLS RESTART {wall} {kind}-walls ok'
                        rate = 20
                    log.write_text(f'TEST RATE target={rate} actual={rate}.0 restored=20.0')
                    (game / f'result-{token}.txt').write_text(result)

                case = dict(suite.CASES[scenario], shop_copy=str(report), heap_mb=1280)
                with patch.object(suite, 'run', fake_client):
                    suite.client(root / scenario, time.monotonic() + 30, case, record)
                self.assertEqual(record['previous_steps'], end)
                self.assertEqual((save / 'level.dat').read_bytes(), b'floor')

    def test_shop_requires_matching_world_building_and_normal_restart(self):
        self.check_shop_restart('bakery', 'SHOP-BUILD')

    def test_shop_floors_require_matching_world_building_and_normal_restart(self):
        for product in ('market-ground', 'bakery-ground'):
            self.check_shop_restart(product, 'SHOP-BUILD')

    def test_meal_requires_matching_world_purchase_and_normal_restart(self):
        self.check_shop_restart('meal', 'NATURAL-MEAL')

    def test_wheat_return_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('return', 'WHEAT-RETURN')

    def test_hall_supply_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-supply', 'HALL-SUPPLY')

    def test_solo_hall_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-solo', 'HALL-SUPPLY')

    def test_hall_ground_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-ground', 'HALL-SUPPLY')

    def test_hall_fitout_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-fitout', 'HALL-SUPPLY')

    def test_hall_frame_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-frame', 'HALL-SUPPLY')

    def test_hall_complete_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-complete', 'HALL-SUPPLY')

    def test_hall_order_only_reopens_copy_with_new_launcher(self):
        for failure in (None, 'original', 'token', 'skipped'):
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                for name, build in [('prepare', 'current'), ('prepare/r237/build/history', 'r237')]:
                    launcher = root / name
                    (launcher / 'mods').mkdir(parents=True)
                    (launcher / 'mods/test.jar').write_text(build)
                    launch = dict(java=build, args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
                    (launcher / 'launch.json').write_text(json.dumps(launch), encoding='utf8')
                record = {}
                case = dict(suite.CASES['hall-order'], heap_mb=1280)

                def fake_client(cmd, log, deadline, game):
                    token = record['phases'][-1]['id']
                    first = record['phases'][0]['id']
                    world = Path('saves') / ('HallOrder-' + first)
                    self.assertEqual((game / 'mods/test.jar').read_text(), cmd[0])
                    if log.stem == 'stop':
                        self.assertEqual(cmd[0], 'r237')
                        (game / world).mkdir(parents=True)
                        (game / world / 'level.dat').write_text('old hall')
                        (game / world / 'session.lock').touch()
                        result = f'PASS HALL-ORDER STOP restart fixture ready {first} R237 cuts=571,639,700,729'
                    else:
                        self.assertEqual(cmd[0], 'current')
                        self.assertEqual('old hall', (game / world / 'level.dat').read_text())
                        self.assertFalse((game / world / 'session.lock').exists())
                        (game / world / 'level.dat').write_text('checked')
                        if failure == 'original':
                            (game.parent / 'r237-game' / world / 'level.dat').write_text('bad')
                        ident = token if failure == 'token' else first
                        missed = 10 if failure == 'skipped' else 0
                        result = f'PASS HALL-ORDER RESTART {ident} R237 copies=4 skipped={missed}'
                    (game / f'result-{token}.txt').write_text(result, encoding='utf8')

                guard = self.assertRaises(ValueError) if failure else contextlib.nullcontext()
                with patch.object(suite, 'run', fake_client), guard:
                    suite.client(root / 'hall-order', time.monotonic() + 30, case, record)
                self.assertEqual(['stop', 'restart'], [p['stage'] for p in record['phases']])

    def test_hall_scaffold_requires_matching_world_and_normal_restart(self):
        self.check_shop_restart('hall-scaffold', 'HALL-SUPPLY')

    def check_shop_restart(self, product, receipt):
        scenario = product if product.startswith('hall-') else 'shop-' + product
        for mismatch in (None, 'world', 'kind', 'rate', 'slow'):
            with self.subTest(mismatch=mismatch), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root / 'prepare/mods').mkdir(parents=True)
                launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
                (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
                record = {}
                case = dict(suite.CASES[scenario], heap_mb=1280)

                def fake_client(cmd, log, deadline, game):
                    token = record['phases'][-1]['id']
                    first = record['phases'][0]['id']
                    args = Path(cmd[1][1:]).read_text(encoding='ascii', errors='replace')
                    self.assertIn('-Dcivitas.smokeScenario=' + scenario, args)
                    if log.stem == 'stop':
                        self.assertNotIn('--quickPlaySingleplayer', args)
                        save = game / 'saves' / ('ShopBuild-' + first)
                        save.mkdir(parents=True)
                        (save / 'level.dat').touch()
                        result = f'PASS {receipt} STOP restart fixture ready {token} {product} observed'
                        rate, actual = 120, 85
                    else:
                        self.assertIn('ShopBuild-' + first, args)
                        self.assertIn('-Dcivitas.resume=' + first, args)
                        world = token if mismatch == 'world' else first
                        kind = 'market' if mismatch == 'kind' else product
                        result = f'PASS {receipt} RESTART {world} {kind} verified'
                        rate = 120 if mismatch == 'rate' else 20
                        actual = 12 if mismatch == 'slow' else 19.95
                    log.write_text(f'TEST RATE target={rate} actual={actual} restored=20\n', encoding='utf8')
                    (game / f'result-{token}.txt').write_text(result, encoding='utf8')

                guard = self.assertRaises(ValueError) if mismatch else contextlib.nullcontext()
                with patch.object(suite, 'run', fake_client), guard:
                    suite.client(root / scenario, time.monotonic() + 30, case, record)
                self.assertEqual(['stop', 'restart'], [p['stage'] for p in record['phases']])

    def test_arrival_rejects_unverified_archive_before_launch(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'prepare/mods').mkdir(parents=True)
            (root / 'prepare/launch.json').write_text('{}', encoding='utf8')
            archive = root / '测试存档/R361/farm-chain.zip'
            archive.parent.mkdir(parents=True)
            archive.write_bytes(b'wrong-world')
            with patch.object(suite, 'ROOT', root), patch.object(suite, 'run') as launch:
                with self.assertRaisesRegex(ValueError, 'wrong R361 archive'):
                    suite.client(root / 'farm-arrival', time.monotonic() + 30, suite.CASES['farm-arrival'], {})
                launch.assert_not_called()

    def test_farm_site_is_a_fresh_run_and_rejects_a_harvest_receipt(self):
        for name in ('farm-site', 'farm-relief', 'farm-chain'):
            with self.subTest(case=name):
                self.check_fresh_farm(name)

    def check_fresh_farm(self, name):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'prepare/mods').mkdir(parents=True)
            launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
            (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
            case = dict(suite.CASES[name], heap_mb=1280)
            record = {}

            def fake_client(cmd, log, deadline, game):
                token = record['phases'][-1]['id']
                args = Path(cmd[1][1:]).read_text(encoding='utf8')
                self.assertIn(f'-Dcivitas.smokeScenario={name}', args)
                self.assertNotIn('-Dcivitas.resume=', args)
                (game / f'result-{token}.txt').write_text('PASS FARM-FIELD RUN plots=56')

            with patch.object(suite, 'run', fake_client), self.assertRaisesRegex(ValueError, 'FARM-FIELD'):
                suite.client(root / name, time.monotonic() + 30, case, record)
            self.assertEqual(['stop' if name == 'farm-relief' else 'run'], [row['stage'] for row in record['phases']])

    def test_farm_cycle_rejects_wrong_restart_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'prepare/mods').mkdir(parents=True)
            launch = dict(java='java', args=['--gameDir', 'unused'], jvm=[], cp='cp', main='main')
            (root / 'prepare/launch.json').write_text(json.dumps(launch), encoding='utf8')
            record = {}
            case = dict(suite.CASES['farm-cycle'], heap_mb=1280)

            def fake_client(cmd, log, deadline, game):
                token = record['phases'][-1]['id']
                world = 'LumberAi-' + record['phases'][0]['id']
                if log.stem == 'stop':
                    save = game / 'saves' / world
                    save.mkdir(parents=True)
                    (save / 'level.dat').touch()
                    result = 'PASS FARM STOP restart fixture ready ' + token
                else:
                    args = Path(cmd[1][1:]).read_text(encoding='ascii', errors='replace')
                    self.assertIn(world, args)
                    self.assertIn('-Dcivitas.resume=' + record['phases'][0]['id'], args)
                    result = 'PASS CITIZEN-GATHERING RESTART tick=48'
                (game / f'result-{token}.txt').write_text(result, encoding='utf8')

            with patch.object(suite, 'run', fake_client), self.assertRaisesRegex(ValueError, 'CITIZEN-GATHERING'):
                suite.client(root / 'farm-cycle', time.monotonic() + 30, case, record)
            self.assertEqual(['stop', 'restart'], [row['stage'] for row in record['phases']])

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
