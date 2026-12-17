import unittest
from datetime import datetime

from services import image_generator
from services.schedule_sender import CACHED_MODES
from services.widget import widget_fallback

PNG = b"\x89PNG\r\n\x1a\n"
NOW = datetime(2026, 10, 5, 8, 10)


class LineModeTests(unittest.TestCase):
    def render(self, tomorrow, mode="line", marker=True):
        return image_generator.generate_schedule_image(
            ["on"] * 24 + ["off"] * 24, tomorrow, NOW, mode, "1.1",
            show_time_marker=marker, region_name="Київ", bot_username="bot")

    def test_one_image_without_published_tomorrow(self):
        for tomorrow in ([], ["unknown"] * 48):
            with self.subTest(tomorrow=tomorrow[:1]):
                images = self.render(tomorrow)
                self.assertEqual(len(images), 1)
                self.assertTrue(images[0].getvalue().startswith(PNG))

    def test_one_image_with_published_tomorrow(self):
        images = self.render(["possible"] * 48)
        self.assertEqual(len(images), 1)
        self.assertTrue(images[0].getvalue().startswith(PNG))

    def test_marker_off_still_renders(self):
        images = self.render([], marker=False)
        self.assertEqual(len(images), 1)

    def test_classic_keeps_two_images_when_tomorrow_published(self):
        self.assertEqual(len(self.render(["on"] * 48, mode="classic")), 2)

    def test_line_is_cached_and_widget_falls_back_to_it(self):
        self.assertIn("line", CACHED_MODES)
        self.assertEqual(widget_fallback("widget:line"), "line")
        self.assertEqual(widget_fallback("widget:junk"), "dynamic")


if __name__ == "__main__":
    unittest.main()
