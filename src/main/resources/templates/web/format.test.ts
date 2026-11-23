import { describe, expect, it } from 'vitest';
import { matches, message, nameOf, show, words } from './format';

describe('format', () => {
  it('reads an error', () => {
    expect(message(new Error('Broken'))).toBe('Broken');
    expect(message('plain')).toBe('plain');
  });

  it('shows values', () => {
    expect(show(null)).toBe('—');
    expect(show('')).toBe('—');
    expect(show(true)).toBe('Yes');
    expect(show(false)).toBe('No');
    expect(show(3)).toBe('3');
  });

  it('turns enum values into words', () => {
    expect(words('IN_PROGRESS')).toBe('In progress');
  });

  it('matches a filter in any value', () => {
    const row = { id: 7, name: 'Biscuit', note: null };
    expect(matches(row, '')).toBe(true);
    expect(matches(row, ' bisc ')).toBe(true);
    expect(matches(row, '7')).toBe(true);
    expect(matches(row, 'luna')).toBe(false);
  });

  it('names a row by id', () => {
    const rows = [{ id: 1, name: 'One' }];
    expect(nameOf(rows, 1, (r) => r.name)).toBe('One');
    expect(nameOf(rows, 2, (r) => r.name)).toBe('#2');
    expect(nameOf(rows, null, (r) => r.name)).toBe('—');
  });
});
