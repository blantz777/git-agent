import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { EntityForm } from '../src/components/EntityForm';
import type { FieldSpec } from '../src/form';

const fields: FieldSpec[] = [
  { key: 'name', label: 'Name', kind: 'text', required: true },
  { key: 'size', label: 'Size', kind: 'choice', required: false, choices: ['SMALL', 'LARGE'] },
  { key: 'ownerId', label: 'Owner', kind: 'ref', required: false, options: () => Promise.resolve([{ value: 7, label: 'Ann' }]) },
  { key: 'done', label: 'Done', kind: 'boolean', required: false },
];

test('checks, saves the values and is done', async () => {
  const save = jest.fn(() => Promise.resolve());
  const done = jest.fn();
  await render(<EntityForm fields={fields} save={save} done={done} submitLabel="Create" />);
  await fireEvent.press(screen.getByText('Create'));
  expect(await screen.findByText('Name is required.')).toBeTruthy();
  await fireEvent.changeText(screen.getByLabelText('name'), 'Box');
  await fireEvent.press(screen.getByLabelText('size:LARGE'));
  await fireEvent.press(await screen.findByLabelText('ownerId:7'));
  await fireEvent(screen.getByLabelText('done'), 'valueChange', true);
  await fireEvent.press(screen.getByText('Create'));
  await waitFor(() => expect(done).toHaveBeenCalled());
  expect(save).toHaveBeenCalledWith({ name: 'Box', size: 'LARGE', ownerId: 7, done: true });
});

test('loads the row, shows a failed save, and deletes', async () => {
  const save = jest.fn(() => Promise.reject(new Error('Taken')));
  const remove = jest.fn(() => Promise.resolve());
  const done = jest.fn();
  await render(
    <EntityForm
      fields={fields}
      load={() => Promise.resolve({ name: 'Old', size: 'SMALL', ownerId: null, done: false })}
      save={save}
      remove={remove}
      done={done}
      submitLabel="Save"
    />,
  );
  expect(await screen.findByDisplayValue('Old')).toBeTruthy();
  await fireEvent.press(screen.getByText('Save'));
  expect(await screen.findByText('Taken')).toBeTruthy();
  await fireEvent.press(screen.getByText('Delete'));
  await waitFor(() => expect(remove).toHaveBeenCalled());
  expect(done).toHaveBeenCalled();
});

test('a row that fails to load says why', async () => {
  await render(
    <EntityForm fields={fields} load={() => Promise.reject(new Error('Gone'))} save={jest.fn()} done={jest.fn()} submitLabel="Save" />,
  );
  expect(await screen.findByText('Gone')).toBeTruthy();
});
