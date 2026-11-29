import { describe, expect, it } from 'vitest';
import { formatDate, formatPercent, plural } from './format';

describe('format helpers', () => {
  it('formats a local date without shifting the day', () => {
    expect(formatDate('2026-11-01')).toBe('Nov 1, 2026');
    expect(formatDate('2026-12-31')).toBe('Dec 31, 2026');
  });

  it('drops trailing zeros from a percent', () => {
    expect(formatPercent(50)).toBe('50%');
    expect(formatPercent(11.11)).toBe('11.11%');
    expect(formatPercent(100)).toBe('100%');
    expect(formatPercent(0)).toBe('0%');
  });

  it('pluralizes by count', () => {
    expect(plural(1, 'task')).toBe('1 task');
    expect(plural(0, 'task')).toBe('0 tasks');
    expect(plural(3, 'linked task')).toBe('3 linked tasks');
  });
});
