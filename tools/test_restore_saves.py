"""Round-trip checks for the shared, offline v27 charter saves."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import acceptance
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
                _, name = acceptance.copy_start(report, game, record, after_lantern=n != 490)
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
