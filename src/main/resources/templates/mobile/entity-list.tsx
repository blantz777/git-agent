import { useEffect, useState } from 'react';
import { FlatList, StyleSheet, Text, View } from 'react-native';
import { Link } from 'expo-router';
import { message } from '@app/core/format';

interface Props<T extends { id: number }> {
  load: () => Promise<T[]>;
  label: (row: T) => string;
  href: (row: T) => string;
  newHref: string;
  empty: string;
}

/** Loads rows and lists them, each a link to its form, with a link to add one. */
export function EntityList<T extends { id: number }>({ load, label, href, newHref, empty }: Props<T>) {
  const [rows, setRows] = useState<T[] | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let live = true;
    load().then(
      (loaded) => live && setRows(loaded),
      (err: unknown) => live && setError(message(err)),
    );
    return () => {
      live = false;
    };
    // Loads once: screens pass a new function on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return (
    <View style={styles.page}>
      <Link href={newHref} style={styles.add}>
        <Text>Add</Text>
      </Link>
      {!!error && <Text accessibilityRole="alert">{error}</Text>}
      {!rows && !error && <Text>Loading…</Text>}
      {rows && rows.length === 0 && <Text>{empty}</Text>}
      {rows && (
        <FlatList
          data={rows}
          keyExtractor={(row) => String(row.id)}
          renderItem={({ item }) => (
            <Link href={href(item)} style={styles.row}>
              <Text>{label(item)}</Text>
            </Link>
          )}
        />
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1, padding: 16, gap: 8 },
  add: { alignSelf: 'flex-end', padding: 8, color: '#0f8b7d', fontWeight: '600' },
  row: { paddingVertical: 14, borderBottomWidth: 1, borderBottomColor: '#e5e5e5', fontSize: 17 },
});
