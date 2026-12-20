"""Async tests run with the event loop's debug mode off.

`IsolatedAsyncioTestCase` turns it on, and debug mode captures a stack for every task and callback, which is
slow enough to dominate a run on a mounted volume. Nothing here relies on its extra warnings.
"""
import asyncio
import unittest.async_case as _async_case

if hasattr(_async_case.IsolatedAsyncioTestCase, "_setupAsyncioRunner"):
    def _quiet_runner(self):
        self._asyncioRunner = asyncio.Runner(debug=False)

    _async_case.IsolatedAsyncioTestCase._setupAsyncioRunner = _quiet_runner
