#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Entry point for building the initial part and the increments of a dataset.

Runs from any directory: the package beside this file is put on the path by
this file's own location. See datasets/batching/build.py for the commands.
"""

import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from batching.build import main  # noqa: E402

if __name__ == "__main__":
    sys.exit(main())
