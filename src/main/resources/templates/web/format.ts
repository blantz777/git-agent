/** The text of an error, for the user. */
export function message(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

/** A value for display: a dash when empty, Yes or No for a flag. */
export function show(value: string | number | boolean | null | undefined): string {
  if (value === null || value === undefined || value === '') {
    return '—';
  }
  if (typeof value === 'boolean') {
    return value ? 'Yes' : 'No';
  }
  return String(value);
}

/** An enum value as words: IN_PROGRESS → In progress. */
export function words(value: string): string {
  const text = value.replace(/_/g, ' ').toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** The label of the row with this id among rows, a dash for none. */
export function nameOf<T extends { id: number }>(
  rows: T[],
  id: number | null,
  label: (row: T) => string,
): string {
  if (id === null) {
    return '—';
  }
  const row = rows.find((r) => r.id === id);
  return row ? label(row) : `#${id}`;
}

/** Whether any of a row's values contains the filter text, ignoring case. */
export function matches(row: object, filter: string): boolean {
  const text = filter.trim().toLowerCase();
  return (
    text === '' ||
    Object.values(row).some((value) => String(value ?? '').toLowerCase().includes(text))
  );
}
