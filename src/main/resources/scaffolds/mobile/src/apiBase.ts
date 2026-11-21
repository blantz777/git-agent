import Constants from 'expo-constants';
import { setApiBase } from '@app/core/api/client';

/**
 * Where the API is: app.json's extra.apiUrl, which create_app sets to the API on this Mac (the iOS
 * Simulator reaches it as localhost; a phone needs the Mac's address).
 */
export const API_URL: string =
  (Constants.expoConfig?.extra?.apiUrl as string | undefined) ?? 'http://localhost:{{port}}/api';

setApiBase(API_URL);
