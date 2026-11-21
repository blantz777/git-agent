import '../src/apiBase';
import { Stack } from 'expo-router';

/**
 * Every screen in one stack, with a back button; the API's address is set first. The header is
 * opaque so screens start below it: on iOS 27 the glass header otherwise covers their first rows.
 */
export default function Layout() {
  return <Stack screenOptions={{ headerTransparent: false }} />;
}
