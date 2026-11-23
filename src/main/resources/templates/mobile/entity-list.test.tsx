import { render, screen } from '@testing-library/react-native';
import { EntityList } from '../src/components/EntityList';

jest.mock('expo-router', () => {
  const { Text } = jest.requireActual('react-native');
  return {
    Link: ({ href, children }: { href: string; children: unknown }) => (
      <Text accessibilityLabel={String(href)}>{children as string}</Text>
    ),
  };
});

const props = {
  label: (r: { id: number }) => `Row ${r.id}`,
  href: (r: { id: number }) => `/rows/${r.id}`,
  newHref: '/rows/new',
  empty: 'No rows yet.',
};

test('lists rows, each linking to its form', async () => {
  await render(<EntityList {...props} load={() => Promise.resolve([{ id: 1 }, { id: 2 }])} />);
  expect(await screen.findByText('Row 2')).toBeTruthy();
  expect(screen.getByLabelText('/rows/1')).toBeTruthy();
  expect(screen.getByLabelText('/rows/new')).toBeTruthy();
});

test('says when there are none, and shows a failure', async () => {
  await render(<EntityList {...props} load={() => Promise.resolve([])} />);
  expect(await screen.findByText('No rows yet.')).toBeTruthy();
  await render(<EntityList {...props} load={() => Promise.reject(new Error('Down'))} />);
  expect(await screen.findByText('Down')).toBeTruthy();
});
