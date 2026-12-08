import { defineConfig } from 'vitest/config';

import opts from './test/options.json' with { type: 'json' };

export default defineConfig({ test: opts.test });
