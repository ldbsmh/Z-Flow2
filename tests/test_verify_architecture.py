#!/usr/bin/env python3
"""Mutation checks: the architecture verifier must reject actual forbidden wiring."""
from pathlib import Path
from tempfile import TemporaryDirectory
import shutil
import unittest
import verify_architecture as arch


class ArchitectureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = TemporaryDirectory()
        cls.root = Path(cls.temporary.name)
        shutil.copy2(arch.ROOT / "settings.gradle.kts", cls.root)
        shutil.copy2(arch.ROOT / "build.gradle.kts", cls.root)
        for module in arch.ALLOWED:
            target = cls.root / module
            target.mkdir()
            shutil.copy2(arch.ROOT / module / "build.gradle.kts", target)
            source = arch.ROOT / module / "src"
            shutil.copytree(source, target / "src", ignore=shutil.ignore_patterns("test*", "androidTest*"))

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def mutate(self, relative, transform, expected):
        path = self.root / relative
        original = path.read_text(encoding="utf-8")
        try:
            changed = transform(original)
            self.assertNotEqual(original, changed, "Mutation must alter the fixture")
            path.write_text(changed, encoding="utf-8")
            errors = arch.verify(self.root)
            self.assertTrue(any(expected in error for error in errors), "\n".join(errors))
        finally:
            path.write_text(original, encoding="utf-8")

    def add_source(self, module, content, expected):
        path = self.root / module / "src/main/java/BoundaryViolation.java"
        try:
            path.write_text(content, encoding="utf-8")
            errors = arch.verify(self.root)
            self.assertTrue(any(expected in error for error in errors), "\n".join(errors))
        finally:
            path.unlink()

    def test_current_production_wiring_passes(self):
        self.assertEqual([], arch.verify(self.root))

    def test_fully_qualified_android_reference_in_core_is_rejected(self):
        self.add_source("window-core", "package dev.local.sunwindowdemo; class BoundaryViolation { android.content.Context context; }", "Android/hook dependency")

    def test_cross_core_reference_is_rejected_even_without_import(self):
        self.add_source("window-core", "package dev.local.sunwindowdemo; class BoundaryViolation { io.relimus.zflow.audio.core.MuteState state; }", "forbidden window-core -> audio-core")

    def test_same_package_android_reference_in_core_is_rejected(self):
        self.add_source("window-core", "package dev.local.sunwindowdemo; class BoundaryViolation { WindowEngine engine; }", "forbidden window-core -> ncengine")

    def test_app_cannot_import_private_backend_implementation(self):
        self.add_source("app", "package io.relimus.zflow; import dev.local.sunwindowdemo.WindowEngine; class BoundaryViolation {}", "backend implementation outside")

    def test_gradle_cross_core_dependency_is_rejected(self):
        self.mutate("window-core/build.gradle.kts", lambda s: s + '\ndependencies { implementation(project(":audio-core")) }\n', "forbidden Gradle project dependencies")

    def test_core_api_export_is_rejected(self):
        self.mutate("ncengine/build.gradle.kts", lambda s: s.replace('implementation(project(":window-core"))', 'api(project(":window-core"))'), "must hide implementations")

    def test_protocol_change_is_rejected(self):
        self.mutate("ncengine/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/Wire.java", lambda s: s.replace("PROTOCOL = 16", "PROTOCOL = 17").replace("PROTOCOL=16", "PROTOCOL=17"), "Wire.PROTOCOL")

    def test_extra_scope_is_rejected(self):
        self.mutate(arch.META + "scope.list", lambda s: s + "\nother.package\n", "pinned entries changed")

    def test_notification_dsl_unhook_registration_is_enforced(self):
        self.mutate("app/src/main/java/io/relimus/zflow/xposed/hook/HookNotificationAction.kt", lambda s: s.replace("HookRegistry.beginInstallation()", "HookRegistry.beginInstallation().also { }", 1).replace("scope.hookMethod", "scope.hookMethodX", 1), "HookRegistry scopes")

    def test_session_writer_is_enforced(self):
        self.mutate("ncengine/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowEngine.java", lambda s: s.replace("synchronized void advance", "void advance"), "synchronized advance")


if __name__ == "__main__":
    unittest.main()
