import { defineConfig, mergeConfig } from 'vitest/config';
import shared from './vitest\u002eshared.js';

export default mergeConfig(shared, defineConfig({}));
