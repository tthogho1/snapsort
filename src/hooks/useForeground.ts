import { useEffect, useState } from 'react';
import { AppState } from 'react-native';

/** True while the app is in the foreground. */
export function useForeground() {
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    const sub = AppState.addEventListener('change', s => setForeground(s === 'active'));
    return () => sub.remove();
  }, []);
  return foreground;
}
