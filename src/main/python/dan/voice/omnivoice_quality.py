from __future__ import annotations

from collections.abc import Sequence


def pcm16_has_content(samples: Sequence[int], rate: int) -> bool:
    if rate <= 0 or not samples or len(samples) * 1000 < rate * 80:
        return False
    window_frames = max(1, round(rate / 100))
    floor = 32768 * 0.001
    occupied_frames = 0
    windows: list[tuple[float, int]] = []
    for start in range(0, len(samples), window_frames):
        window = samples[start : start + window_frames]
        energy = 0
        for value in window:
            energy += value * value
            if abs(value) > floor:
                occupied_frames += 1
        windows.append((energy / len(window), len(window)))
    if occupied_frames * 1000 < rate * 10:
        return False
    threshold_power = max(floor * floor, max(power for power, _ in windows) * 0.01**2)
    active_frames = sum(frames for power, frames in windows if power > threshold_power)
    return active_frames * 1000 >= rate * 80
