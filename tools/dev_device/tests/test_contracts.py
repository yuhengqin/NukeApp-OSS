import hashlib
import io
import json
import os
import subprocess
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from nuke_dev import device, frames, snapshot


def hierarchy(*nodes):
    return '<hierarchy>' + ''.join(nodes) + '</hierarchy>'


def control(text='', desc='', rid='safe', package=device.HOST_PACKAGE):
    return (f'<node package="{package}" text="{text}" content-desc="{desc}" resource-id="{rid}" '
            'class="android.widget.Button" clickable="true" enabled="true" bounds="[0,0][100,100]"/>')


class DeviceContracts(unittest.TestCase):
    def test_target_validates_actual_label_uniqueness_and_package(self):
        safe = hierarchy(control(text='Settings'))
        self.assertEqual('Settings', device._target(safe, device.HOST_PACKAGE, None, 'safe', clickable=True)['text'])
        for label in ('点赞', '发送', '删除', 'Follow', 'Like'):
            with self.assertRaises(PermissionError):
                device._target(hierarchy(control(desc=label)), device.HOST_PACKAGE, None, 'safe', clickable=True)
        with self.assertRaises(RuntimeError):
            device._target(hierarchy(control(), control()), device.HOST_PACKAGE, None, 'safe', clickable=True)
        with self.assertRaises(RuntimeError):
            device._target(hierarchy(control(text='Settings', package='another.app')), device.HOST_PACKAGE, 'Settings', None, clickable=True)
        with self.assertRaises(RuntimeError):
            device._target(hierarchy(control()), device.HOST_PACKAGE, None, 'safe', clickable=True)
        with self.assertRaises(ValueError):
            device._target(safe, device.HOST_PACKAGE, None, None, clickable=True)
        with self.assertRaises(RuntimeError):
            device._target(hierarchy(control(text='Settings'), control(text='删除', rid='danger')), device.HOST_PACKAGE, 'Settings', None, clickable=True)

    @patch('nuke_dev.device.require_focus', side_effect=['window 1', 'window 2'])
    def test_tap_target_refuses_window_change(self, focus):
        driver = Mock()
        driver.dump_hierarchy.return_value = hierarchy(control(text='Settings'))
        with self.assertRaises(RuntimeError):
            device.checked_target('test', driver, device.HOST_PACKAGE, 'Settings', None, clickable=True)

    def test_nested_lock_validates_live_ancestor_and_serial(self):
        serial = f'test-{os.getpid()}'
        command = [sys.executable, '-c', 'from nuke_dev.device import device_lock; import sys;\nwith device_lock(sys.argv[1], timeout=0.1): pass', serial]
        with device.device_lock(serial, session=True) as env:
            self.assertEqual(0, subprocess.run(command, env=env, capture_output=True).returncode)
            self.assertNotEqual(0, subprocess.run(command[:-1]+['different'], env=env, capture_output=True).returncode)
        self.assertNotEqual(0, subprocess.run(command, env=env, capture_output=True).returncode)

    def test_nested_operations_are_serialized(self):
        import time
        serial = f'test-parallel-{os.getpid()}'
        command = [sys.executable, '-c', 'from nuke_dev.device import device_lock; import time,sys;\nwith device_lock(sys.argv[1], timeout=2): time.sleep(0.18)', serial]
        with device.device_lock(serial, session=True) as env:
            start = time.monotonic()
            first = subprocess.Popen(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            second = subprocess.Popen(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            first.communicate(timeout=3)
            second.communicate(timeout=3)
            self.assertEqual(0, first.returncode)
            self.assertEqual(0, second.returncode)
            self.assertGreaterEqual(time.monotonic()-start, 0.35)

    @patch('nuke_dev.snapshot.read_backup', return_value={'originalApk': {'sha256': 'a'*64, 'certificates': ['old'], 'versionCode': 6}})
    @patch('nuke_dev.apk.sha256', return_value='b'*64)
    @patch('nuke_dev.device.verify_apk_before_install', return_value={'certificates': ['different'], 'versionCode': 6})
    @patch('nuke_dev.apk.installed_hash', return_value='a'*64)
    @patch('nuke_dev.device.subprocess.run')
    def test_install_rejects_different_signer_before_adb_install(self, run, *_):
        with self.assertRaises(ValueError):
            device.install_apk('test', Path('candidate.apk'), Path('snapshot'))
        run.assert_not_called()

    @patch('nuke_dev.snapshot.read_backup', return_value={'originalApk': {'sha256': 'a'*64, 'certificates': ['same'], 'versionCode': 6}})
    @patch('nuke_dev.apk.sha256', return_value='b'*64)
    @patch('nuke_dev.apk.installed_hash', return_value='a'*64)
    @patch('nuke_dev.device.subprocess.run')
    def test_install_preflight_rejects_unrecoverable_version_and_missing_entry(self, run, *_):
        with patch('nuke_dev.device.verify_apk_before_install', return_value={'certificates': ['same'], 'versionCode': 7}):
            with self.assertRaisesRegex(ValueError, 'installed versionCode'):
                device.install_apk('test', Path('candidate.apk'), Path('snapshot'))
        with patch('nuke_dev.device.verify_apk_before_install', side_effect=AssertionError('Modern metadata missing')):
            with self.assertRaisesRegex(AssertionError, 'Modern metadata missing'):
                device.install_apk('test', Path('candidate.apk'), Path('snapshot'))
        run.assert_not_called()

    @patch('nuke_dev.device._ledger', return_value=(Path('/unused'), {'ports': {}, 'dirs': {}}))
    def test_cleanup_rejects_unregistered_targets(self, ledger):
        with self.assertRaises(PermissionError):
            device.cleanup('test', [39315], [], 'a'*32)

    def test_lsposed_filters_pid_generation_time(self):
        lines = '\n'.join(f'[ 2026-12-20T10:00:0{i}.100    10617: {pid}: 1 I/LSPosedFramework ] ({device.HOST_PACKAGE})[io.github.nuke.oss,NukeApp-OSS,a,0,1] libxposed102_reload gen={gen} status=READY' for i,pid,gen in [(0,5,2),(1,6,2),(2,5,3),(3,5,2)])
        import re
        found = device._lsposed_matches(lines, re.compile('status=READY'), '2026-12-20T10:00:01', 5, device.HOST_PACKAGE, 2)
        self.assertEqual(1, len(found))
        self.assertEqual('2026-12-20T10:00:03.100', found[0]['time'])

    def test_gfxinfo_no_samples_is_invalid(self):
        self.assertFalse(frames._parse_gfxinfo('no frames')['valid'])
        result = frames._parse_gfxinfo('---PROFILEDATA---\nFlags,FrameTimelineVsyncId,IntendedVsync,FrameCompleted\n0,1,1000000,21000000\n---PROFILEDATA---')
        self.assertTrue(result['valid'])
        self.assertEqual(1, result['frames'])
        self.assertEqual(20., result['p95Ms'])

    @patch.dict(os.environ, {'TRACE_PROCESSOR_BIN': 'trace_processor'})
    @patch('nuke_dev.frames.subprocess.run')
    def test_frame_timeline_counts_only_frames_with_deadlines_for_the_scene_process(self, run):
        run.return_value = subprocess.CompletedProcess([], 0,
            'duration_ms,budget_ms,missed\n9,8.3,1\n10,16.7,0\n8,[NULL],0\n', '')
        result = frames._frame_timeline(Path('trace'), 123)
        self.assertIn('p.pid = 123', run.call_args.args[0][-1])
        self.assertEqual(2, result['frames'])
        self.assertEqual(1, result['unmatchedFrames'])
        self.assertEqual(50, result['deadlineMissPercent'])
        run.return_value.stdout = 'duration_ms,budget_ms,missed\n8,[NULL],0\n'
        self.assertFalse(frames._frame_timeline(Path('trace'), 123)['valid'])


class SnapshotContracts(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.archive = Path(self.temp.name) / 'state.tar.gz'

    def create_archive(self, entries):
        manifest = {}
        with tarfile.open(self.archive, 'w:gz') as archive:
            for name, content in entries:
                member = tarfile.TarInfo(name)
                member.uid = member.gid = 123
                member.mode = 0o700
                member.type = tarfile.DIRTYPE if content is None else tarfile.REGTYPE
                member.size = len(content or b'')
                archive.addfile(member, None if content is None else io.BytesIO(content))
                rel = name.removeprefix('nuke/').removeprefix('nuke') or '.'
                manifest[rel] = dict(kind='dir' if content is None else 'file', uid=123, gid=123,
                                     mode=0o700, context='u:object_r:app_data_file:s0',
                                     sha256=None if content is None else hashlib.sha256(content).hexdigest())
        return manifest

    def test_empty_and_nested_backup(self):
        snapshot._validate_archive(self.archive, self.create_archive([]))
        expected = self.create_archive([('nuke', None), ('nuke/scripts', None), ('nuke/scripts/id', None), ('nuke/scripts/id/file name', b'probe')])
        snapshot._validate_archive(self.archive, expected)
        expected['scripts/id/file name']['sha256'] = '0'*64
        with self.assertRaises(ValueError):
            snapshot._validate_archive(self.archive, expected)

    def test_archive_rejects_escape_and_truncation(self):
        expected = self.create_archive([('nuke', None), ('nuke/../other', b'x')])
        with self.assertRaises(ValueError):
            snapshot._validate_archive(self.archive, expected)
        self.archive.write_bytes(b'broken')
        with self.assertRaises(tarfile.ReadError):
            snapshot._validate_archive(self.archive, {})

    def test_cross_device_or_directory_snapshot_rejected(self):
        directory = Path(self.temp.name)
        for serial, remote in [('another', snapshot.DEFAULT_STATE_DIR), ('same', '/sdcard')]:
            (directory/'manifest.json').write_text(json.dumps({'schema': 2, 'serial': serial, 'remoteDir': remote}))
            with self.assertRaises(ValueError):
                snapshot.read_backup('same', directory)

    def test_special_tar_members_cannot_be_authorized_by_manifest(self):
        with tarfile.open(self.archive, 'w:gz') as archive:
            link = tarfile.TarInfo('nuke/escape')
            link.type = tarfile.SYMTYPE; link.linkname = '/data/user/0'
            archive.addfile(link)
        with self.assertRaises(ValueError):
            snapshot._validate_archive(self.archive, {'escape': {'kind': None}})

    def test_interrupted_rename_rolls_back_with_original_inventory(self):
        journal = Path(self.temp.name)/'restore.json'
        before = {'.': {'kind': 'dir'}, 'original': {'kind': 'file'}}
        desired = {'.': {'kind': 'dir'}, 'new': {'kind': 'file'}}
        manifest = {'archiveSha256': 'digest', 'entries': desired}
        journal.write_text(json.dumps({'serial': 'same', 'archiveSha256': 'digest', 'token': 'a'*32, 'before': before}))
        with patch('nuke_dev.snapshot._remote_entries', side_effect=[{},before,before]), patch('nuke_dev.snapshot.adb_su') as root, patch('nuke_dev.snapshot._remove_transaction'):
            self.assertFalse(snapshot._recover('same', journal, manifest))
        self.assertTrue('mv ' in root.call_args.args[1]); self.assertFalse(journal.exists())

    def test_failed_final_apk_check_retains_previous_and_journal(self):
        journal = Path(self.temp.name)/'restore.json'
        before = {'.': {'kind': 'dir'}, 'original': {'kind': 'file'}}
        desired = {'.': {'kind': 'dir'}, 'new': {'kind': 'file'}}
        manifest = {'archiveSha256': 'digest', 'entries': desired, 'originalApk': {'sha256': 'original'}}
        journal.write_text(json.dumps({'serial': 'same', 'archiveSha256': 'digest', 'token': 'a'*32, 'before': before}))
        with patch('nuke_dev.snapshot._remote_entries', side_effect=[desired,before]), patch('nuke_dev.apk.installed_hash', return_value='different'), patch('nuke_dev.snapshot._remove_transaction') as remove:
            with self.assertRaises(RuntimeError): snapshot._recover('same', journal, manifest)
        self.assertTrue(journal.exists()); remove.assert_not_called()

    def test_staging_errors_leave_original_directory_untouched(self):
        directory = Path(self.temp.name)
        before = {'.': {'kind': 'dir'}, 'original': {'kind': 'file'}}
        manifest = {'archiveSha256': 'digest', 'entries': {'.': {'kind': 'dir'}, 'new': {'kind': 'file'}},
                    'originalApk': {'sha256': 'original'}}
        for reason in ('No space left on device', 'Invalid archive data'):
            with self.subTest(reason=reason), patch('nuke_dev.snapshot.read_backup', return_value=manifest), \
                    patch('nuke_dev.apk.installed_hash', return_value='original'), patch('nuke_dev.snapshot._ensure_stopped'), \
                    patch('nuke_dev.snapshot._remote_entries', side_effect=[before, before, {}, before]), \
                    patch('nuke_dev.snapshot.subprocess.run'), patch('nuke_dev.snapshot.adb_su', side_effect=[None,
                        subprocess.CalledProcessError(1, 'tar', stderr=reason)]) as root, \
                    patch('nuke_dev.snapshot._remove_transaction') as remove:
                with self.assertRaises(subprocess.CalledProcessError):
                    snapshot.restore('same', directory)
                self.assertFalse(any('mv ' in call.args[1] for call in root.call_args_list))
                self.assertFalse((directory / 'restore.json').exists())
                remove.assert_called_once()

    def test_disconnect_retains_journal_until_same_device_recovery(self):
        directory = Path(self.temp.name)
        journal = directory / 'restore.json'
        before = {'.': {'kind': 'dir'}, 'original': {'kind': 'file'}}
        manifest = {'archiveSha256': 'digest', 'entries': {'.': {'kind': 'dir'}, 'new': {'kind': 'file'}},
                    'originalApk': {'sha256': 'original'}}
        offline = subprocess.CalledProcessError(1, 'adb', stderr='device offline')
        with patch('nuke_dev.snapshot.read_backup', return_value=manifest), \
                patch('nuke_dev.apk.installed_hash', return_value='original'), patch('nuke_dev.snapshot._ensure_stopped'), \
                patch('nuke_dev.snapshot._remote_entries', side_effect=[before, offline]), \
                patch('nuke_dev.snapshot.adb_su', side_effect=offline):
            with self.assertRaisesRegex(RuntimeError, 'Restore interrupted'):
                snapshot.restore('same', directory)
        self.assertTrue(journal.exists())
        with self.assertRaisesRegex(RuntimeError, 'does not belong'):
            snapshot._recover('different', journal, manifest)
        with patch('nuke_dev.snapshot._remote_entries', side_effect=[before, {}, before]), \
                patch('nuke_dev.snapshot._remove_transaction') as remove:
            self.assertFalse(snapshot._recover('same', journal, manifest))
        self.assertFalse(journal.exists()); remove.assert_called_once()

    @patch('nuke_dev.snapshot.adb_su')
    def test_recursive_inventory_handles_whitespace(self, adb):
        # Build the NUL records explicitly so octal escapes cannot consume the first digit of a UID.
        adb.return_value.stdout = '\0'.join(['.', 'dir', '123|123|700|u:object_r:app_data_file:s0', '', 'nested/a b', 'file', '123|123|600|u:object_r:app_data_file:s0', 'a'*64, ''])
        result = snapshot._remote_entries('same', snapshot.DEFAULT_STATE_DIR)
        self.assertEqual('a'*64, result['nested/a b']['sha256'])
        self.assertNotIn('-maxdepth', adb.call_args.args[1])


if __name__ == '__main__':
    unittest.main()
