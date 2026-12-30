"""Offline bridge checks. Run with PYTHONPATH=src/main/python python -m unittest discover tests."""
from pathlib import Path
import unittest

import voice_bridge as bridge

RATE = 16000


def setUpModule():
    settings = Path(__file__).resolve().parents[1] / "local/assets/speech.json"
    bridge.configure(settings.read_text())


class Speech(unittest.TestCase):
    def test_expanded_number_keeps_its_visual_span(self):
        source = "Za 300 metrów skręć w prawo."
        [(speech, start, size, offsets)] = bridge.plan(source)
        self.assertIn("trzysta", speech)
        self.assertEqual((start, size), (0, len(source)))
        self.assertEqual(offsets[6] - offsets[3], len("trzysta"))
        self.assertEqual(offsets, sorted(offsets))

    def test_spacing_and_units_keep_original_positions(self):
        source = "   Za 15  min i 9 s."
        [(speech, start, size, offsets)] = bridge.plan(source)
        self.assertEqual((start, size), (3, len(source) - 3))
        self.assertEqual(len(offsets), size + 1)
        self.assertEqual(offsets[7] - offsets[5], 1)
        self.assertEqual(offsets[-2] - offsets[-3], len("sekund"))
        self.assertEqual(offsets[-1], len(speech))

    def test_opening_respects_breaks(self):
        first = "Tuż za lasem zaczyna się objazd."
        second = "Trzymaj się prawej strony."
        self.assertEqual(len(bridge.plan(first + " " + second)), 1)
        self.assertEqual(len(bridge.plan(first + "\n" + second)), 2)
        self.assertEqual(bridge.plan("Pojedziemy do Krakowa? Możemy. Czekasz? Tak.")[0][0],
                         "Pojedziemy do Krakowa?")

    def test_numbers_are_bounded_after_pronunciation(self):
        source = " ".join(["999"] * 55)
        clips = bridge.plan(source)
        self.assertEqual(" ".join(source[i:i+n] for _, i, n, _ in clips), source)
        self.assertEqual(" ".join(text for text, *_ in clips), bridge.spoken(source))
        for speech, _, size, positions in clips:
            self.assertLessEqual(len(speech), bridge.PHRASE_LIMIT)
            self.assertEqual(len(positions), size + 1)
            self.assertEqual(positions, sorted(positions))


class Recognition(unittest.TestCase):
    def setUp(self):
        self.live = bridge.Recognition()

    def test_confirmed_words_survive_a_revision_until_the_full_final(self):
        words = [" Jedź", " prosto", " za", " mostem"]
        starts = [.4, 1, 1.5, 2]
        self.assertEqual(self.live.text(words, starts, 0, False), "Jedź prosto za")
        self.assertEqual(self.live.text(words, starts, 0, False), "Jedź prosto za mostem")
        changed = [" Jedź", " wolno", " za", " mostem", " do"]
        times = starts + [2.4]
        self.assertEqual(self.live.text(changed, times, 0, False), "Jedź prosto za mostem")
        self.assertEqual(self.live.text(changed, times, 0, True), "Jedź wolno za mostem do")

    def test_an_uncertain_ending_does_not_retract_the_last_visible_word(self):
        def read(ending):
            return self.live.text([" Jedź", " " + ending], [.4, 1], 0, False)

        read("wolno")
        self.assertEqual(read("wolno"), "Jedź wolno")
        self.assertEqual(read("woln"), "Jedź wolno")
        self.assertEqual(read("wolniej"), "Jedź wolno")
        self.assertEqual(read("wolniej"), "Jedź wolniej")

    def test_pause_and_empty_final_keep_the_confirmed_word(self):
        self.assertEqual(self.live.text([" Dzień"], [.16], 0, False), "")
        self.assertEqual(self.live.text([" Dzień", " dobry"], [.16, .64], 0, False), "Dzień")
        complete = "Dzień dobry."
        self.assertEqual(self.live.text([" Dzień", " dobry", "."], [.16, .64, .88], 0, False), complete)
        self.assertEqual(self.live.text([" Dzień"], [.16], 0, False), complete)
        self.assertEqual(self.live.text([], [], 0, True), complete)

    def test_late_period_and_clipped_context_at_a_sentence_boundary(self):
        # The period shares a frame with the next word. Only the end of
        # the previous word is audible in the extra second of context.
        for _ in range(2):
            self.live.text([" Jedź", " prosto", ".", " Za", " mostem", " skręć"],
                           [.4, 2.4, 2.96, 2.96, 3.52, 4], 0, False)
        start = self.live.start_sample(7 * RATE, False)
        self.assertEqual(start, round(1.96 * RATE))
        result = self.live.text([" sto", ".", " Za", " mostem", " skręć", " tutaj"],
                                [.44, .96, .96, 1.56, 2.04, 2.48], start, True)
        self.assertEqual(result, "Jedź prosto. Za mostem skręć tutaj")

    def test_repeated_word_straddling_a_cut_is_not_collapsed(self):
        for _ in range(2):
            self.live.text([" Jeszcze", " raz", ".", " Raz", " wystarczy"],
                           [.4, 2.8, 2.88, 2.96, 3.52], 0, False)
        start = self.live.start_sample(7 * RATE, False)
        result = self.live.text([" raz", ".", " Raz", " wystarczy"],
                                [.84, .92, 1, 1.56], start, True)
        self.assertEqual(result, "Jeszcze raz. Raz wystarczy")
        # A clipped first occurrence should not consume the second one.
        result = self.live.text([" Raz", " wystarczy"], [1, 1.56], start, True)
        self.assertEqual(result, "Jeszcze raz. Raz wystarczy")

    def test_a_rejected_loop_cannot_poison_the_next_reading(self):
        for _ in range(2):
            self.assertEqual(self.live.text([" tak"] * 7, [n * .4 for n in range(7)], 0, False), "")
        words = [" Droga", " prowadzi", " do", " lasu"]
        self.assertEqual(self.live.text(words, [.1, .6, 1., 1.2], 0, False), "Droga prowadzi do")

    def test_slow_decoder_does_not_skip_the_undecoded_middle(self):
        start = self.live.start_sample(12 * RATE, False)
        self.live.text([" Droga", " jest", " zamknięta"], [1, 5, 11], start, False)
        start = self.live.start_sample(24 * RATE, False)
        self.assertLessEqual(start, 11 * RATE)
        self.assertGreaterEqual(start, 8 * RATE)
        seconds = start / RATE
        result = self.live.text([" zamknięta", " do", " jutra"], [t - seconds for t in (11, 13, 17)],
                                start, True)
        self.assertEqual(result, "Droga jest zamknięta do jutra")

    def test_long_silence_preserves_the_unfinished_last_word(self):
        self.live.start_sample(12 * RATE, False)
        self.live.text([" Czekaj", " za", " mostem"], [1, 2.4, 3.8], 0, False)
        for t in (20, 28, 36):
            start = self.live.start_sample(t * RATE, False)
            text = self.live.text([], [], start, t == 36)
        self.assertEqual(text, "Czekaj za mostem")

    def test_incomplete_token_and_empty_update(self):
        text = self.live.text([" W", " środku", " są", " dz"], [0, .12, .48, .64], 0, False)
        self.assertEqual(text, "W środku są")
        self.assertEqual(self.live.text([], [], 0, False), text)
        final = self.live.text([" W", " środku", " są", " drzwi", "."], [0, .12, .48, .64, .88], 0, True)
        self.assertEqual(final, "W środku są drzwi.")

    def test_context_is_decoded_twice_but_displayed_once(self):
        for _ in range(2):
            self.live.text([" Jedź", " prosto", ".", " Za", " mostem", " skręć"],
                      [.4, 2.4, 2.56, 3, 3.52, 4], 0, False)
        begin = self.live.start_sample(7 * RATE, False)
        self.assertEqual(begin, 2 * RATE)
        self.assertEqual(self.live.text([], [], begin, False), "Jedź prosto. Za mostem skręć")
        final = self.live.text([" prosto", ".", " Za", " mostem", " skręć", " w", " lewo", "."],
                          [.4, .56, 1, 1.52, 2, 2.4, 2.56, 2.96], begin, True)
        self.assertEqual(final, "Jedź prosto. Za mostem skręć w lewo.")
