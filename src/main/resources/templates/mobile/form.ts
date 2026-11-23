/** How a field is edited. */
export type Kind =
  | 'text'
  | 'multiline'
  | 'email'
  | 'integer'
  | 'decimal'
  | 'boolean'
  | 'date'
  | 'datetime'
  | 'choice'
  | 'ref';

/** One field of a form. */
export interface FieldSpec {
  key: string;
  label: string;
  kind: Kind;
  required: boolean;
  choices?: readonly string[];
  options?: () => Promise<{ value: number; label: string }[]>;
}

/** A form's values: text for most fields, a flag for a switch. */
export type FormValues = Record<string, string | boolean>;

/** The form's values for a row, or empty ones for a new row. */
export function toForm(fields: FieldSpec[], row?: Record<string, unknown>): FormValues {
  const values: FormValues = {};
  for (const f of fields) {
    const value = row?.[f.key];
    values[f.key] =
      f.kind === 'boolean' ? value === true : value === null || value === undefined ? '' : String(value);
  }
  return values;
}

/** The input to save, or the first problem with the values. */
export function fromForm(
  fields: FieldSpec[],
  values: FormValues,
): { input?: Record<string, unknown>; error?: string } {
  const input: Record<string, unknown> = {};
  for (const f of fields) {
    const value = values[f.key];
    if (f.kind === 'boolean') {
      input[f.key] = value === true;
      continue;
    }
    const text = String(value ?? '').trim();
    if (text === '') {
      if (f.required) return { error: `${f.label} is required.` };
      input[f.key] = null;
      continue;
    }
    if (f.kind === 'integer' || f.kind === 'decimal' || f.kind === 'ref') {
      const n = Number(text);
      if (!Number.isFinite(n) || (f.kind !== 'decimal' && !Number.isInteger(n))) {
        return { error: `${f.label} must be a ${f.kind === 'decimal' ? 'number' : 'whole number'}.` };
      }
      input[f.key] = n;
    } else {
      input[f.key] = text;
    }
  }
  return { input };
}
