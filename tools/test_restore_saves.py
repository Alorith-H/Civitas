"""Round-trip checks for the shared, offline v27 charter saves."""
import importlib.util
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import acceptance
import pack_save
import restore_saves


class CharterArchiveTests(unittest.TestCase):
    def test_distinct_copies_and_supply_history(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            self.assertEqual(folder, restore_saves.restore())
            for n in restore_saves.STEPS:
                report = folder / str(n) / 'survival-start' / 'report.json'
                game = Path(tmp) / str(n) / 'game'
                record = {}
                cfg = json.loads(report.read_text(encoding='utf8'))['config']
                topped_up = bool(cfg.get('nuggets') or cfg.get('after_nuggets'))
                _, name = acceptance.copy_start(report, game, record, after_lantern=n != 490, after_nuggets=topped_up)
                expected = {628: (1, 7), 631: (2, 15), 632: (3, 23), 633: (4, 31), 634: (5, 39),
                            663: (6, 47), 666: (6, 47), 678: (6, 47), 694: (6, 47),
                            704: (6, 47), 710: (6, 47), 719: (6, 47), 724: (6, 47), 726: (6, 47),
                            727: (7, 55), 728: (8, 63), 729: (9, 71), 740: (10, 79),
                            756: (10, 79), 772: (10, 79), 794: (10, 79), 803: (10, 79), 813: (10, 79),
                            856: (10, 79), 924: (10, 79), 980: (10, 79),
                            1084: (10, 79), 1119: (10, 79)}.get(n, (0, 0))
                self.assertEqual(expected, (len(list(game.glob('nugget-delivery-*.txt'))),
                                            record.get('external_iron_nuggets', 0)))
                if topped_up:
                    self.assertGreater(record['external_iron_nuggets'], 0)
                    with self.assertRaises(ValueError):
                        acceptance.inspect_start(report, after_lantern=True)
                else:
                    with self.assertRaises(ValueError):
                        acceptance.inspect_start(report, after_lantern=True, after_nuggets=True)
                self.assertEqual(n, record['previous_steps'])
                self.assertEqual(int(n != 490), record.get('external_raw_iron', 0))
                self.assertEqual(int(n != 490), len(list(game.glob('lantern-delivery-*.txt'))))
                source = Path(record['source']) / 'level.dat'
                copy = game / 'saves' / name / 'level.dat'
                self.assertEqual(source.read_bytes(), copy.read_bytes())
                self.assertFalse(source.samefile(copy))
                with self.assertRaises(ValueError):
                    acceptance.inspect_start(report, after_lantern=n == 490)
            changed = folder / '490' / 'survival-start' / 'report.json'
            changed.write_text('local', encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'preserved'):
                restore_saves.restore()
            self.assertEqual('local', changed.read_text(encoding='utf8'))

    def test_report_links_survive_relocation_and_reject_another_branch(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            report = folder / '535' / 'survival-start' / 'report.json'
            with patch('kelp_audit.audit', return_value={}) as replay:
                acceptance.audit_kelp(report)
                self.assertEqual(replay.call_args.args[0].parents[3].name, '511')
            proof = json.loads(report.read_text(encoding='utf8'))
            proof['source'] = proof['source'].replace('/511/', '/509/')
            report.write_text(json.dumps(proof), encoding='utf8')
            with self.assertRaisesRegex(ValueError, 'history'):
                restore_saves.check_reports(folder)
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_kelp(report)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'fed comparison requires nbtlib')
    def test_meals_are_isolated_from_the_starving_parent(self):
        import restore_meals
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder, hunger = restore_meals.restore()
            parent = Path(tmp) / 'acceptance' / 'charter-v27' / '631' / 'survival-start' / 'report.json'
            self.assertEqual(631, acceptance.inspect_start(parent, after_lantern=None)[4])
            self.assertEqual(3, len(hunger))
            self.assertGreaterEqual(min(hunger), 70)
            with self.assertRaises(ValueError):
                acceptance.inspect_start(folder / 'report.json', after_lantern=None)
            log = folder / 'restart.log'
            log.write_text(log.read_text() + 'RATIONS offered bread=5\n')
            with self.assertRaises(ValueError):
                restore_meals.verify(folder, parent)
            with self.assertRaisesRegex(ValueError, 'preserved'):
                restore_meals.restore()
            self.assertTrue(log.read_text().endswith('bread=5\n'))

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'split comparison requires nbtlib')
    def test_fed_632_requires_partial_receipt_and_original_starving_crew(self):
        import restore_meals
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder, hunger = restore_meals.restore(632)
            self.assertGreaterEqual(min(hunger), 70)
            parents = Path(tmp) / 'acceptance' / 'charter-v27'
            with self.assertRaises(ValueError):
                restore_meals.verify(folder, parents / '631' / 'survival-start' / 'report.json')
            parent = parents / '632' / 'survival-start' / 'report.json'
            with self.assertRaises(ValueError):
                acceptance.inspect_start(folder / 'report.json', after_lantern=None)
            log = folder / 'delivery.log'
            text = log.read_text(encoding='utf8')
            for old in ('RATIONS first bread=1', '请将面包×4', 'SURVIVAL ration confirmed'):
                self.assertEqual(text.count(old), 1)
                log.write_text(text.replace(old, ''), encoding='utf8')
                with self.assertRaises(ValueError):
                    restore_meals.verify(folder, parent)
            log.write_text(text, encoding='utf8')
            self.assertEqual(hunger, restore_meals.verify(folder, parent))

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'glass audit requires nbtlib')
    def test_replay_glass_from_shared_furnaces(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            def replay(step):
                return acceptance.audit_glass(folder / str(step) / 'survival-start' / 'report.json')

            first = replay(561)
            self.assertEqual((535, 5, 1, 6, None), (first['start'], first['carried'], first['smelted'],
                                                     first['collected'], first['closing']))
            next_run = replay(612)
            self.assertEqual((584, 0, 6, 6), (next_run['start'], next_run['carried'], next_run['smelted'],
                                               next_run['collected']))
            self.assertEqual(dict(sand=2, fuel=1, glass=4, cook=2, burn=99), next_run['closing'])
            last = replay(627)
            self.assertEqual(next_run['closing'], last['opening'])
            self.assertEqual((612, 4, 2, 6, None), (last['start'], last['carried'], last['smelted'],
                                                     last['collected'], last['closing']))
            with self.assertRaisesRegex(ValueError, 'no outstanding'):
                replay(584)
            log = folder / '612' / 'survival-start' / 'restart.log'
            log.write_bytes(log.read_bytes().replace(b'glass count=6', b'glass count=5'))
            with self.assertRaisesRegex(ValueError, 'unexpected glass batch'):
                replay(612)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_real_nugget_replay_requires_prior_iron_and_both_receipts(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            report = folder / '628' / 'survival-start' / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((612, 628, 1, 7, 8, 2, 1), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((124, 73, 166), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            with self.assertRaises(ValueError):
                acceptance.audit_nuggets(folder / '627' / 'survival-start' / 'report.json')
            for pattern in ('lantern-delivery-*.txt', 'nugget-delivery-*.txt'):
                receipt, = (report.parent / 'game').glob(pattern)
                original = receipt.read_bytes()
                receipt.write_bytes(original.replace(b' 627 ', b' 626 ') if 'nugget-' in pattern else b'')
                with self.assertRaises(ValueError):
                    restore_saves.check_reports(folder)
                receipt.write_bytes(original)
            restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_make_torches_from_zero_stock_with_saved_fuel_and_sticks(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore() / '632' / 'survival-start'
            report = folder / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((631, 632, 0, 8, 8, 0, 3), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((134, 73, 166), outcome['target'])
            log = folder / 'restart.log'
            original = log.read_text(encoding='utf8')
            # Removing a whole recipe leaves the remaining log internally consistent.
            # The two closed worlds must still expose the missing physical inputs.
            for drop in (('Charcoal loaded ', 'Charcoal collected '), ('Fittings 4 minecraft:stick paid=',)):
                rows = [row for row in original.splitlines() if not any(tag in row for tag in drop)]
                self.assertEqual(len(original.splitlines()) - len(drop), len(rows))
                log.write_text('\n'.join(rows) + '\n', encoding='utf8')
                with self.assertRaisesRegex(ValueError, 'saved charcoal or sticks'):
                    acceptance.audit_nuggets(report)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_next_lantern_extends_the_first_receipt_without_replacing_it(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '628' / 'survival-start'
            child = folder / '631' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((628, 631, 0, 8, 8, 1, 0), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((128, 73, 166), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old, = (prior / 'game').glob('nugget-delivery-*.txt')
            inherited = child / 'game' / old.name
            self.assertEqual(old.read_bytes(), inherited.read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            # Even a coordinated change to the old receipt and its summary must fail the parent comparison.
            inherited.write_bytes(old.read_bytes().replace(b' 1 7 ', b' 2 6 '))
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = inherited.read_text()
            proof['external_iron_nuggets'] = 6
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_794_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '794' / 'survival-start'
            child = folder / '803' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((794, 803, 803, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.003858770401315, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertNotIn('Charcoal loaded', log)
            self.assertIn('请将面包×2 放入市政厅工地箱', log)
            self.assertIn('请将面包×3 放入市政厅工地箱', log)
            self.assertIn('SURVIVAL physical v27 placed=803 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_803_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '803' / 'survival-start'
            child = folder / '813' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((803, 813, 813, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.001252106943113, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected BlockPos{x=121, y=71, z=158}', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('SURVIVAL physical v27 placed=813 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_813_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '813' / 'survival-start'
            child = folder / '856' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((813, 856, 856, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(120, proof['config']['rate'])
            self.assertEqual(120.0, phase['tps']['target'])
            self.assertEqual(114.71200535695625, phase['tps']['actual'])
            self.assertEqual(20.0, phase['tps']['restored'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected BlockPos{x=121, y=71, z=158}', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('请将面包×6 放入市政厅工地箱', log)
            self.assertIn('hall=856/1153', log)
            self.assertIn('SURVIVAL physical v27 placed=856 desks=1', log)
            self.assertIn('TEST RATE target=120 actual=114.71200535695625 restored=20.0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_856_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '856' / 'survival-start'
            child = folder / '924' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((856, 924, 924, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(120, proof['config']['rate'])
            self.assertEqual(120.0, phase['tps']['target'])
            self.assertEqual(117.51319739795302, phase['tps']['actual'])
            self.assertEqual(20.0, phase['tps']['restored'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertIn('Ration gathered kelp ', log)
            self.assertIn('Founding meal worker=', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected BlockPos{x=121, y=71, z=158}', log)
            self.assertIn('请将面包×6 放入市政厅工地箱', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('hall=924/1153', log)
            self.assertIn('SURVIVAL physical v27 placed=924 desks=1', log)
            self.assertIn('TEST RATE target=120 actual=117.51319739795302 restored=20.0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_924_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '924' / 'survival-start'
            child = folder / '980' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((924, 980, 980, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(120, proof['config']['rate'])
            self.assertEqual(120.0, phase['tps']['target'])
            self.assertEqual(119.31955887596713, phase['tps']['actual'])
            self.assertEqual(20.0, phase['tps']['restored'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Founding meal worker=', log)
            self.assertIn('请将面包×1 放入市政厅工地箱', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('hall=980/1153', log)
            self.assertIn('SURVIVAL physical v27 placed=980 desks=1', log)
            self.assertIn('TEST RATE target=120 actual=119.31955887596713 restored=20.0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_980_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '980' / 'survival-start'
            child = folder / '1084' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((980, 1084, 1084, 79), (proof['previous_steps'],
                                                     phase['closed']['steps'],
                                                     int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                     proof['external_iron_nuggets']))
            self.assertEqual(120, proof['config']['rate'])
            self.assertEqual(120.0, phase['tps']['target'])
            self.assertEqual(119.98606457645826, phase['tps']['actual'])
            self.assertEqual(20.0, phase['tps']['restored'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertIn('Ration gathered kelp ', log)
            self.assertIn('Founding meal worker=', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('请将面包×6 放入市政厅工地箱', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('hall=1084/1153', log)
            self.assertIn('SURVIVAL physical v27 placed=1084 desks=1', log)
            self.assertIn('TEST RATE target=120 actual=119.98606457645826 restored=20.0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_1084_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '1084' / 'survival-start'
            child = folder / '1119' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((1084, 1119, 1119, 79), (proof['previous_steps'],
                                                       phase['closed']['steps'],
                                                       int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                       proof['external_iron_nuggets']))
            self.assertEqual(120, proof['config']['rate'])
            self.assertEqual(120.0, phase['tps']['target'])
            self.assertEqual(99.09133094987862, phase['tps']['actual'])
            self.assertEqual(20.0, phase['tps']['restored'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertIn('Ration gathered kelp ', log)
            self.assertIn('Founding meal worker=', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('请将面包×3 放入市政厅工地箱', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('请将面包×6 放入市政厅工地箱', log)
            self.assertIn('hall=1119/1153', log)
            self.assertIn('SURVIVAL physical v27 placed=1119 desks=1', log)
            self.assertIn('TEST RATE target=120 actual=99.09133094987862 restored=20.0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_fourth_lantern_uses_one_saved_torch(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '632' / 'survival-start'
            child = folder / '633' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((632, 633, 0, 8, 8, 3, 2), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((138, 73, 166), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(3, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            inherited.write_bytes(oldest.read_bytes().replace(b' 1 7 ', b' 2 6 '))
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = '\n'.join(marker.read_text().strip() for marker in
                                                (old[0], old[1], inherited))
            proof['external_iron_nuggets'] = 22
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_fifth_lantern_waits_for_peer_torch(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '633' / 'survival-start'
            child = folder / '634' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((633, 634, 0, 8, 8, 2, 1), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((128, 73, 173), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(4, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            inherited.write_bytes(oldest.read_bytes().replace(b' 1 7 ', b' 2 6 '))
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = '\n'.join(marker.read_text().strip() for marker in
                                                (old[0], old[1], old[2], inherited))
            proof['external_iron_nuggets'] = 30
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_sixth_lantern_uses_last_torch_then_builds_oak_roof(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '634' / 'survival-start'
            child = folder / '663' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((634, 663, 0, 8, 8, 1, 0), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((134, 73, 173), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(5, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            inherited.write_bytes(oldest.read_bytes().replace(b' 1 7 ', b' 2 6 '))
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = '\n'.join(marker.read_text().strip() for marker in
                                                (old[0], old[1], old[2], old[3], inherited))
            proof['external_iron_nuggets'] = 38
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '663' / 'survival-start'
            child = folder / '666' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            self.assertEqual((663, 666, 47), (proof['previous_steps'],
                                              proof['phases'][-1]['closed']['steps'],
                                              proof['external_iron_nuggets']))
            self.assertNotIn('NUGGETS ', acceptance.log_text(child / 'restart.log'))
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_666_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '666' / 'survival-start'
            child = folder / '678' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((666, 678, 677, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertNotIn('NUGGETS ', acceptance.log_text(child / 'restart.log'))
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_678_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '678' / 'survival-start'
            child = folder / '694' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((678, 694, 690, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_694_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '694' / 'survival-start'
            child = folder / '704' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((694, 704, 704, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.00151751118535, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Charcoal ', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_704_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '704' / 'survival-start'
            child = folder / '710' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((704, 710, 709, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.013356852162865, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Charcoal ', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_710_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '710' / 'survival-start'
            child = folder / '719' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((710, 719, 717, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.00473044240322, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Charcoal ', log)
            # 林川 picked an apple from a felled oak and ate it on his own; no external food was added.
            self.assertIn('Founding meal worker=b5b25650-2834-4402-b844-5bcaddc5cdfd item=minecraft:apple '
                          'hunger=37->82 remaining=0', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_719_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '719' / 'survival-start'
            child = folder / '724' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((719, 724, 724, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.002719260890903, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertNotIn('Charcoal ', log)
            # 林川 went hungry and waited at the depot for bread that never arrived; the ration request grew 3 -> 5.
            self.assertIn('请将面包×3 放入市政厅工地箱', log)
            self.assertIn('缺口已增加，以下为当前所需总数。请将面包×5 放入市政厅工地箱', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_oak_roof_continues_from_724_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '724' / 'survival-start'
            child = folder / '726' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((724, 726, 726, 47), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.002544380771358, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertNotIn('Charcoal ', log)
            self.assertNotIn('Planted ', log)
            # The ration request starts at five loaves; the closed checkpoint records 726 steps.
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('SURVIVAL physical v27 placed=726 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_740_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '740' / 'survival-start'
            child = folder / '756' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((740, 756, 756, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.00222383397265, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertIn('请将面包×4 放入市政厅工地箱', log)
            self.assertIn('请将面包×5 放入市政厅工地箱', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Founding campfire worker=bbc8745f', log)
            self.assertIn('Founding meal worker=a831ab73', log)
            self.assertIn('hunger=45->90 remaining=0', log)
            self.assertIn('SURVIVAL physical v27 placed=756 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_756_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '756' / 'survival-start'
            child = folder / '772' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((756, 772, 772, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.003733565388067, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Planted ', log)
            self.assertIn('请将面包×3 放入市政厅工地箱', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected', log)
            self.assertIn('Founding campfire worker=bbc8745f', log)
            self.assertIn('Founding meal invitation cook=bbc8745f-f3c5-4347-8e03-7b0728149df4 diner=b5b25650-2834-4402-b844-5bcaddc5cdfd since=152450 placed=2', log)
            self.assertIn('Founding meal worker=b5b25650', log)
            self.assertIn('hunger=0->45 remaining=0', log)
            self.assertIn('hunger=45->90 remaining=0', log)
            self.assertIn('SURVIVAL physical v27 placed=772 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    def test_spruce_roof_continues_from_772_without_delivery(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '772' / 'survival-start'
            child = folder / '794' / 'survival-start'
            report = child / 'report.json'
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(10, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            proof = json.loads(report.read_text())
            phase = proof['phases'][-1]
            self.assertEqual((772, 794, 794, 79), (proof['previous_steps'],
                                                   phase['closed']['steps'],
                                                   int(phase['result'].rsplit(' ', 1)[1].split('/')[0]),
                                                   proof['external_iron_nuggets']))
            self.assertEqual(20.006409344380923, phase['tps']['actual'])
            log = acceptance.log_text(child / 'restart.log')
            self.assertNotIn('NUGGETS ', log)
            self.assertNotIn('Fittings ', log)
            self.assertNotIn('Founding campfire', log)
            self.assertNotIn('Founding meal', log)
            self.assertIn('请将面包×1 放入市政厅工地箱', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected', log)
            self.assertIn('SURVIVAL physical v27 placed=794 desks=1', log)
            with self.assertRaisesRegex(ValueError, 'expected one original nugget handoff'):
                acceptance.audit_nuggets(report)
            # Without a fresh delivery the saved receipts must still match the parent byte for byte.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            (child / 'game' / oldest.name).write_bytes(replacement)
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 78
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_hanging_lantern_from_saved_oak_log_makes_four_torches(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '726' / 'survival-start'
            child = folder / '727' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((726, 727, 0, 8, 8, 0, 3), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((129, 73, 157), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(6, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            log = acceptance.log_text(child / 'restart.log')
            self.assertIn('Fittings 4 minecraft:torch paid={minecraft:charcoal=1, minecraft:stick=1}', log)
            self.assertIn('Fittings 1 minecraft:lantern paid={minecraft:iron_nugget=8, minecraft:torch=1}', log)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            inherited.write_bytes(replacement)
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 46
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_second_hanging_lantern_from_stored_torches(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '727' / 'survival-start'
            child = folder / '728' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((727, 728, 0, 8, 8, 3, 2), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((133, 73, 157), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(7, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            log = acceptance.log_text(child / 'restart.log')
            self.assertIn('Fittings 1 minecraft:lantern paid={minecraft:iron_nugget=8, minecraft:torch=1}', log)
            self.assertNotIn('Fittings 4 minecraft:torch', log)
            self.assertNotIn('Charcoal ', log)
            self.assertNotIn('Founding campfire', log)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            inherited.write_bytes(replacement)
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 54
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_third_hanging_lantern_grower_burns_oak_log(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '728' / 'survival-start'
            child = folder / '729' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((728, 729, 0, 8, 8, 2, 5), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((129, 73, 161), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(8, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            log = acceptance.log_text(child / 'restart.log')
            self.assertIn('Fittings 4 minecraft:torch paid={minecraft:charcoal=1, minecraft:stick=1} maker=a831ab73', log)
            self.assertIn('Fittings 1 minecraft:lantern paid={minecraft:iron_nugget=8, minecraft:torch=1} maker=a831ab73', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Founding meal worker=bbc8745f', log)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            inherited.write_bytes(replacement)
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 62
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'nugget audit requires nbtlib')
    def test_fourth_hanging_lantern_then_spruce_roof_from_stored_torches(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            prior = folder / '729' / 'survival-start'
            child = folder / '740' / 'survival-start'
            report = child / 'report.json'
            outcome = acceptance.audit_nuggets(report)
            self.assertEqual((729, 740, 0, 8, 8, 5, 4), tuple(outcome[k] for k in (
                'start', 'end', 'held', 'supplied', 'used', 'torches_before', 'torches_after')))
            self.assertEqual((133, 73, 161), outcome['target'])
            self.assertEqual((132, 69, 176), outcome['box'])
            old = sorted((prior / 'game').glob('nugget-delivery-*.txt'))
            self.assertEqual(9, len(old))
            for marker in old:
                self.assertEqual(marker.read_bytes(), (child / 'game' / marker.name).read_bytes())
            for marker in (child / 'game').glob('nugget-delivery-*.txt'):
                saved = marker.read_bytes()
                marker.unlink()
                with self.assertRaises(ValueError):
                    acceptance.audit_nuggets(report)
                marker.write_bytes(saved)
            log = acceptance.log_text(child / 'restart.log')
            self.assertIn('Fittings 1 minecraft:lantern paid={minecraft:iron_nugget=8, minecraft:torch=1} maker=bbc8745f', log)
            self.assertNotIn('Fittings 4 minecraft:torch', log)
            self.assertIn('Charcoal loaded', log)
            self.assertIn('Charcoal collected', log)
            self.assertIn('施工进度 730/1153', log)
            self.assertIn('hall=740/1153', log)
            # Even a coordinated change to an inherited receipt and its summary must fail the parent comparison.
            oldest = next(marker for marker in old if marker.read_bytes().split()[4] == b'627')
            inherited = child / 'game' / oldest.name
            saved = oldest.read_bytes()
            replacement = saved.replace(b' 1 7 ', b' 2 6 ')
            self.assertNotEqual(saved, replacement)
            inherited.write_bytes(replacement)
            proof = json.loads(report.read_text())
            proof['nugget_receipt'] = proof['nugget_receipt'].replace(saved.decode().strip(),
                                                                      replacement.decode().strip())
            proof['external_iron_nuggets'] = 70
            report.write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, 'unrelated'):
                acceptance.audit_nuggets(report)
            with self.assertRaisesRegex(ValueError, 'broken charter history'):
                restore_saves.check_reports(folder)

    @unittest.skipUnless(importlib.util.find_spec('nbtlib'), 'export requires nbtlib')
    def test_stage_only_shared_test_data(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            folder = restore_saves.restore()
            source = folder / '561' / 'survival-start'
            run = folder.parent / 'replay' / 'survival-start'
            shutil.copytree(source, run)
            report = run / 'report.json'
            data = json.loads(report.read_text(encoding='utf8'))
            data['config']['start_copy'] = str((source / data['config']['start_copy']).resolve())
            data['source'] = str((source / data['source']).resolve())
            report.write_text(json.dumps(data), encoding='utf8')
            world = next((run / 'game' / 'saves').iterdir())
            (run / 'game' / 'options.txt').write_text('private')
            (world / 'session.lock').write_text('closed')
            with (run / 'restart.log').open('a', encoding='utf8') as log:
                log.write('\n[CHAT] private\n')
            with patch.object(restore_saves, 'restore', return_value=folder):
                output, digest = pack_save.pack(report)
                self.assertEqual((output, digest), pack_save.pack(report))
                staged = folder.parent / 'export'
                restore_saves.unpack(output, digest, (561,), staged)
                exported = staged / '561' / 'survival-start'
                _, save, _, _, step, _ = acceptance.inspect_start(exported / 'report.json', after_lantern=True)
                self.assertEqual(step, 561)
                self.assertEqual((save / 'level.dat').read_bytes(), (world / 'level.dat').read_bytes())
                self.assertFalse((save / 'session.lock').exists())
                self.assertFalse((exported / 'game' / 'options.txt').exists())
                self.assertNotIn('private', (exported / 'restart.log').read_text(encoding='utf8'))
                self.assertNotIn(tmp, (exported / 'report.json').read_text(encoding='utf8'))
                (world / 'playerdata' / 'other.dat').write_bytes(b'unexpected')
                with self.assertRaisesRegex(ValueError, 'unreviewed'):
                    pack_save.pack(report)

    def test_wrong_checksum_never_publishes_a_folder(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)), \
                patch.object(restore_saves, 'SHA256', '0' * 64):
            with self.assertRaisesRegex(ValueError, 'differs'):
                restore_saves.restore()
            self.assertFalse((Path(tmp) / 'acceptance' / 'charter-v27').exists())

    def test_upgrade_checks_the_base_before_adding_a_snapshot(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(acceptance, 'BUILD', Path(tmp)):
            with patch.object(restore_saves, 'ADDITIONS', {}), \
                    patch.object(restore_saves, 'STEPS', restore_saves.BASE_STEPS):
                folder = restore_saves.restore()
            report = folder / '535' / 'survival-start' / 'report.json'
            new = folder / '561'
            original = report.read_bytes()
            identity = report.stat().st_ino
            report.write_bytes(b'local')
            with self.assertRaisesRegex(ValueError, 'preserved'):
                restore_saves.restore()
            self.assertFalse(new.exists())
            self.assertEqual(b'local', report.read_bytes())
            report.write_bytes(original)
            with patch.dict(restore_saves.ADDITIONS, {561: '0' * 64}):
                with self.assertRaisesRegex(ValueError, 'differs'):
                    restore_saves.restore()
            self.assertFalse(new.exists())
            self.assertEqual(folder, restore_saves.restore())
            self.assertEqual(identity, report.stat().st_ino)
            self.assertTrue((new / 'survival-start' / 'report.json').is_file())


if __name__ == '__main__':
    unittest.main()
