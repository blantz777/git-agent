import { setApiBase } from '@app/core/api/client';
import { API_URL } from '../src/apiBase';

jest.mock('@app/core/api/client');

test('the app calls the API on this Mac', () => {
  expect(API_URL).toMatch(/^http:\/\/.+\/api$/);
  expect(setApiBase).toHaveBeenCalledWith(API_URL);
});
