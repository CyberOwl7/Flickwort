# SPDX-License-Identifier: GPL-3.0-only
"""Stores the tables of a network the way that the engine reads them."""

import numpy as np


def rows(matrix):
    """The bytes of a table: the scale of each row, and then all numbers as single bytes."""
    scale = np.abs(matrix).max(1) / 127
    scale[scale == 0] = 1
    return floats(scale) + np.rint(matrix / scale[:, None]).astype(np.int8).tobytes()


def floats(numbers):
    return numbers.astype("<f4").tobytes()
