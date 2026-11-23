import { fromForm, toForm, type FieldSpec } from '../src/form';

const fields: FieldSpec[] = [
  { key: 'name', label: 'Name', kind: 'text', required: true },
  { key: 'count', label: 'Count', kind: 'integer', required: false },
  { key: 'price', label: 'Price', kind: 'decimal', required: false },
  { key: 'done', label: 'Done', kind: 'boolean', required: false },
  { key: 'ownerId', label: 'Owner', kind: 'ref', required: false },
];

test('a row becomes text, and empty values for a new one', () => {
  expect(toForm(fields, { name: 'A', count: 2, price: null, done: true, ownerId: 3 })).toEqual({
    name: 'A',
    count: '2',
    price: '',
    done: true,
    ownerId: '3',
  });
  expect(toForm(fields)).toEqual({ name: '', count: '', price: '', done: false, ownerId: '' });
});

test('values become the input, with numbers and nulls', () => {
  expect(fromForm(fields, { name: ' A ', count: '2', price: '1.5', done: true, ownerId: '' })).toEqual({
    input: { name: 'A', count: 2, price: 1.5, done: true, ownerId: null },
  });
});

test('a missing required value or a bad number is the problem', () => {
  expect(fromForm(fields, { name: '', count: '', price: '', done: false, ownerId: '' }).error).toBe(
    'Name is required.',
  );
  expect(fromForm(fields, { name: 'A', count: '2.5', price: '', done: false, ownerId: '' }).error).toBe(
    'Count must be a whole number.',
  );
  expect(fromForm(fields, { name: 'A', count: '', price: 'x', done: false, ownerId: '' }).error).toBe(
    'Price must be a number.',
  );
});
