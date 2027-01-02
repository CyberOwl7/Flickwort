# SPDX-License-Identifier: GPL-3.0-only
"""Lets several processes work on a long list."""
from collections import deque
from contextlib import contextmanager
from itertools import islice
from multiprocessing import Pool


@contextmanager
def helpers(**options):
    """A Pool that finishes what it has started at the end. Windows can't end one while results are still on their way."""
    pool = Pool(**options)
    try:
        yield pool
    finally:
        pool.close()
        pool.join()


def in_order(pool, function, items, waiting=12):
    """Yields what `function` makes of each of `items`. Like Pool.imap, but it only reads a few of them in advance, so that
    a whole file does not end up in the memory, and nothing is left to do if nobody wants the rest."""
    items = iter(items)
    started = deque(pool.apply_async(function, (item,)) for item in islice(items, waiting))
    while started:
        yield started.popleft().get()
        started.extend(pool.apply_async(function, (item,)) for item in islice(items, 1))
