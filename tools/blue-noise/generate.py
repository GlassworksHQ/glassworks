#!/usr/bin/env python3
"""Makes the 64x64 blue-noise tile in core's Grain.kt (void and cluster, Ulichney 1993). Writes to stdout, touches nothing.

Usage: python3 tools/blue-noise/generate.py    needs numpy; the same tile every time
"""
import numpy as np

SIZE = 64
SIGMA = 1.9
LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"


def tile(size: int = SIZE, seed: int = 4709) -> np.ndarray:
    """Every value 0..63 equally often, neighbors as far apart in value as they get, wrapping at the edges."""
    d = np.minimum(np.arange(size), size - np.arange(size)).astype(float)
    spread = np.exp(-(d[:, None] ** 2 + d[None, :] ** 2) / (2 * SIGMA**2))

    def energy_of(dots: np.ndarray) -> np.ndarray:
        return np.real(np.fft.ifft2(np.fft.fft2(dots.astype(float)) * np.fft.fft2(spread)))

    def around(at: tuple) -> np.ndarray:
        return np.roll(spread, at, (0, 1))

    def cluster(dots, energy):
        return np.unravel_index(np.argmax(np.where(dots, energy, -np.inf)), dots.shape)

    def void(dots, energy):
        return np.unravel_index(np.argmin(np.where(dots, np.inf, energy)), dots.shape)

    dots = np.zeros((size, size), bool)
    dots.flat[np.random.RandomState(seed).permutation(size * size)[: size * size // 10]] = True
    energy = energy_of(dots)
    while True:  # even out the first dots
        out = cluster(dots, energy)
        dots[out] = False
        energy -= around(out)
        into = void(dots, energy)
        dots[into] = True
        energy += around(into)
        if into == out:
            break
    rank = np.zeros((size, size), int)
    left, e = dots.copy(), energy.copy()
    for r in range(int(dots.sum()) - 1, -1, -1):
        at = cluster(left, e)
        left[at] = False
        e -= around(at)
        rank[at] = r
    for r in range(int(dots.sum()), size * size):
        at = void(dots, energy)
        dots[at] = True
        energy += around(at)
        rank[at] = r
    return rank * 64 // (size * size)


if __name__ == "__main__":
    text = "".join(LETTERS[v] for v in tile().ravel())
    print("\n".join(text[i : i + 256] for i in range(0, len(text), 256)))
