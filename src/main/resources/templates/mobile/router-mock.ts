jest.mock('expo-router', () => {
  const { Text } = jest.requireActual('react-native');
  return {
    Link: ({ href, children }: { href: string; children: unknown }) => (
      <Text accessibilityLabel={String(href)}>{children as string}</Text>
    ),
    Stack: { Screen: () => null },
    useRouter: () => ({ back: mockBack }),
    useLocalSearchParams: () => ({ id: '1' }),
  };
});
