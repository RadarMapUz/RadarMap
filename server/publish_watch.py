#!/usr/bin/env python3
"""Точка входа launchd (uz.radarmap.publish.plist): вся работа — в release_runner."""
import sys

import release_runner

if __name__ == "__main__":
    sys.exit(release_runner.main())
