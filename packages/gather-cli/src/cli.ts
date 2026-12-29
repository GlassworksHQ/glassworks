#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// `npx @glassworks/gather <command>` — delegates straight to the zero-dependency Gather CLI.
import { pathToFileURL } from 'node:url';
import { resolveCliEntry } from './index.ts';

await import(pathToFileURL(resolveCliEntry()).href);
