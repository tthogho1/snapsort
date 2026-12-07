import { StyleSheet, Text, View } from 'react-native';
import { Button } from './Button';
import { colors, space } from './theme';

type Props = {
  message: string;
  actionLabel?: string;
  onAction?: () => void;
  testID?: string;
};

/** Notice that something must be set first (MSG-001 / MSG-002), with an optional action. */
export function SetupBanner({ message, actionLabel, onAction, testID }: Props) {
  return (
    <View style={styles.banner} testID={testID} accessibilityRole="alert">
      <Text style={styles.text}>{message}</Text>
      {actionLabel && onAction ? (
        <Button title={actionLabel} variant="secondary" onPress={onAction} testID={testID && `${testID}-action`} />
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  banner: {
    backgroundColor: colors.warnBg,
    borderColor: colors.warnBorder,
    borderWidth: 1,
    borderRadius: 8,
    padding: space.m,
    gap: space.s,
  },
  text: { color: colors.text, fontSize: 15 },
});
