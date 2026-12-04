/**
 * Holds the signed-in user for the whole app. Owner: Gavin.
 * On load it calls GET /api/auth/me, so a valid session cookie restores the user after a refresh.
 * A 401 for the current session clears the user so RequireAuth redirects to /sign-in.
 */
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { authApi } from '../api/auth';
import { advanceSessionVersion, setUnauthenticatedHandler } from '../api/client';
import type { MeResponse, TeamRole } from '../api/types';

interface AuthState {
  /** null = signed out (or not loaded yet — check `loading`). */
  me: MeResponse | null;
  loading: boolean;
  /** Sets the signed-in user after login or after updating account details. */
  setMe: (me: MeResponse | null) => void;
  signOut: () => Promise<void>;
  /** The user's role in a team, or null if not a member. */
  roleIn: (teamId: number) => TeamRole | null;
  isSystemAdmin: boolean;
}

const AuthContext = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Pick<AuthState, 'me' | 'loading'>>({ me: null, loading: true });
  const { me, loading } = session;

  useEffect(() => {
    let cancelled = false;
    function finishRestoring(me: MeResponse | null) {
      if (!cancelled) {
        setSession((current) => current.loading ? { me, loading: false } : current);
      }
    }
    authApi.me().then(finishRestoring, () => finishRestoring(null));
    return () => {
      cancelled = true;
    };
  }, []);

  const setMe = useCallback((me: MeResponse | null) => {
    setSession({ me, loading: false });
  }, []);

  useEffect(() => {
    setUnauthenticatedHandler(() => {
      setSession((current) => current.me === null ? current : { ...current, me: null });
    });
    return () => setUnauthenticatedHandler(null);
  }, []);

  const signOut = useCallback(async () => {
    try {
      await authApi.logout();
    } catch {
      // Already signed out on the server (expired session); clear the local state anyway.
    }
    advanceSessionVersion();
    setMe(null);
  }, [setMe]);

  const value = useMemo<AuthState>(
    () => ({
      me,
      loading,
      setMe,
      signOut,
      roleIn: (teamId) => me?.teams.find((t) => t.teamId === teamId)?.role ?? null,
      isSystemAdmin: me?.user.systemRole === 'SYSTEM_ADMIN',
    }),
    [me, loading, setMe, signOut],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside <AuthProvider>');
  return ctx;
}
