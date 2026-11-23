import { useEffect, useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Switch, Text, TextInput, View } from 'react-native';
import { message, words } from '@app/core/format';
import { fromForm, toForm, type FieldSpec, type FormValues } from '../form';

interface Props {
  fields: FieldSpec[];
  load?: () => Promise<object>;
  save: (input: Record<string, unknown>) => Promise<unknown>;
  remove?: () => Promise<unknown>;
  done: () => void;
  submitLabel: string;
}

/** A form over the fields: loads the row to edit, checks the values, saves or deletes. */
export function EntityForm({ fields, load, save, remove, done, submitLabel }: Props) {
  const [values, setValues] = useState<FormValues>(() => toForm(fields));
  const [options, setOptions] = useState<Record<string, { value: number; label: string }[]>>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let live = true;
    load?.().then(
      (row) => live && setValues(toForm(fields, row as Record<string, unknown>)),
      (err: unknown) => live && setError(message(err)),
    );
    fields
      .filter((f) => f.options)
      .forEach((f) =>
        f.options!().then(
          (list) => live && setOptions((o) => ({ ...o, [f.key]: list })),
          () => undefined,
        ),
      );
    return () => {
      live = false;
    };
    // Loads once: screens pass a new function on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const set = (key: string, value: string | boolean) => setValues((v) => ({ ...v, [key]: value }));

  const run = async (action: () => Promise<unknown>) => {
    setBusy(true);
    setError('');
    try {
      await action();
      done();
    } catch (err) {
      setError(message(err));
    } finally {
      setBusy(false);
    }
  };

  const submit = () => {
    const { input, error: problem } = fromForm(fields, values);
    if (problem || !input) {
      setError(problem ?? '');
      return;
    }
    void run(() => save(input));
  };

  return (
    <ScrollView contentContainerStyle={styles.form}>
      {fields.map((f) => (
        <View key={f.key} style={styles.field}>
          <Text style={styles.label}>
            {f.label}
            {f.required ? ' *' : ''}
          </Text>
          {f.kind === 'boolean' ? (
            <Switch
              accessibilityLabel={f.key}
              value={values[f.key] === true}
              onValueChange={(v) => set(f.key, v)}
            />
          ) : f.kind === 'choice' || f.kind === 'ref' ? (
            <View style={styles.chips}>
              {(f.kind === 'choice'
                ? (f.choices ?? []).map((c) => ({ value: c, label: words(c) }))
                : (options[f.key] ?? []).map((o) => ({ value: String(o.value), label: o.label }))
              ).map((c) => (
                <Pressable
                  key={c.value}
                  accessibilityLabel={`${f.key}:${c.value}`}
                  accessibilityState={{ selected: values[f.key] === c.value }}
                  onPress={() => set(f.key, c.value)}
                  style={[styles.chip, values[f.key] === c.value && styles.chosen]}
                >
                  <Text>{c.label}</Text>
                </Pressable>
              ))}
            </View>
          ) : (
            <TextInput
              accessibilityLabel={f.key}
              value={String(values[f.key] ?? '')}
              onChangeText={(t) => set(f.key, t)}
              multiline={f.kind === 'multiline'}
              keyboardType={
                f.kind === 'integer' || f.kind === 'decimal'
                  ? 'numeric'
                  : f.kind === 'email'
                    ? 'email-address'
                    : 'default'
              }
              placeholder={f.kind === 'date' ? 'YYYY-MM-DD' : f.kind === 'datetime' ? 'YYYY-MM-DDTHH:MM' : ''}
              autoCapitalize={f.kind === 'email' ? 'none' : 'sentences'}
              style={styles.input}
            />
          )}
        </View>
      ))}
      {!!error && (
        <Text accessibilityRole="alert" style={styles.error}>
          {error}
        </Text>
      )}
      <Pressable accessibilityRole="button" disabled={busy} onPress={submit} style={styles.button}>
        <Text style={styles.buttonText}>{submitLabel}</Text>
      </Pressable>
      {remove && (
        <Pressable
          accessibilityRole="button"
          disabled={busy}
          onPress={() => void run(remove)}
          style={styles.delete}
        >
          <Text>Delete</Text>
        </Pressable>
      )}
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  form: { padding: 16, gap: 14 },
  field: { gap: 6 },
  label: { fontWeight: '600' },
  input: { borderWidth: 1, borderColor: '#cfcfcf', borderRadius: 8, padding: 10, fontSize: 16 },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: { paddingVertical: 6, paddingHorizontal: 12, borderRadius: 16, backgroundColor: '#eee' },
  chosen: { backgroundColor: '#bfe3de' },
  error: { color: '#b3261e' },
  button: { padding: 14, borderRadius: 10, backgroundColor: '#0f8b7d', alignItems: 'center' },
  buttonText: { color: '#fff', fontWeight: '600' },
  delete: { padding: 14, alignItems: 'center' },
});
