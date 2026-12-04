import { act, within, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { StrictMode } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { authApi } from '../../api/auth';
import { api, ApiError } from '../../api/client';
import type { MeResponse } from '../../api/types';
import { AuthProvider } from '../../auth/AuthContext';
import { RequireAuth } from '../../auth/RequireAuth';
import { SignInPage, lockoutMessage } from './pages';

const me: MeResponse = {
  user: { userId: 2, email: 'lead@usc.edu', displayName: 'Lena Lead', systemRole: 'USER', activated: true, createdAt: '2026-11-01T00:00:00Z', version: 1 },
  teams: [],
};

function renderSignIn() {
  return render(
    <AuthProvider>
      <MemoryRouter initialEntries={['/sign-in']}>
        <Routes>
          <Route path="/sign-in" element={<SignInPage />} />
          <Route path="/teams" element={<p>Teams page</p>} />
        </Routes>
      </MemoryRouter>
    </AuthProvider>,
  );
}

function fillAndSubmit() {
  fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'lead@usc.edu' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Password1' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

describe('SignInPage', () => {
  it('signs in and goes to the teams page', async () => {
    vi.spyOn(authApi, 'me').mockRejectedValue(new ApiError(401, 'UNAUTHENTICATED', 'Please sign in.'));
    const login = vi.spyOn(authApi, 'login').mockResolvedValue(me);
    renderSignIn();
    fillAndSubmit();
    expect(await screen.findByText('Teams page')).toBeInTheDocument();
    expect(login).toHaveBeenCalledWith({ email: 'lead@usc.edu', password: 'Password1' });
  });

  it('opens the teams page on the first Google sign-in while a startup session check is pending', async () => {
    type AccountsId = NonNullable<Window['google']>['accounts']['id'];
    const initialize = vi.fn<AccountsId['initialize']>();
    const renderButton = vi.fn<AccountsId['renderButton']>();
    vi.stubEnv('VITE_GOOGLE_CLIENT_ID', 'test-client');
    vi.stubEnv('VITE_DEV_USER_ID', '');
    vi.stubGlobal('google', { accounts: { id: { initialize, renderButton } } });

    const pendingSessionChecks: Array<(response: Response) => void> = [];
    const unauthorized = () => Response.json(
      { error: { code: 'UNAUTHENTICATED', message: 'Please sign in.' } },
      { status: 401 },
    );
    const fetchMock = vi.fn((path: string) => {
      if (path === '/api/auth/me') {
        return new Promise<Response>((resolve) => {
          pendingSessionChecks.push(resolve);
        });
      }
      return Promise.resolve(path === '/api/auth/google' ? Response.json(me) : unauthorized());
    });
    vi.stubGlobal('fetch', fetchMock);

    render(
      <StrictMode>
        <AuthProvider>
          <MemoryRouter initialEntries={['/sign-in']}>
            <Routes>
              <Route path="/sign-in" element={<SignInPage />} />
              <Route path="/teams" element={<RequireAuth><p>Teams page</p></RequireAuth>} />
            </Routes>
          </MemoryRouter>
        </AuthProvider>
      </StrictMode>,
    );
    await waitFor(() => expect(renderButton).toHaveBeenCalled());
    expect(pendingSessionChecks.length).toBeGreaterThan(0);

    const googleCallback = initialize.mock.calls[0]![0].callback;
    await act(async () => googleCallback({ credential: 'test-google-credential' }));
    expect(screen.getByText('Teams page')).toBeInTheDocument();
    expect(fetchMock).toHaveBeenCalledWith('/api/auth/google', expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ credential: 'test-google-credential' }),
    }));

    await act(async () => {
      for (const resolve of pendingSessionChecks) resolve(unauthorized());
    });
    expect(screen.getByText('Teams page')).toBeInTheDocument();

    await act(async () => {
      await expect(api.get('/api/teams')).rejects.toMatchObject({ status: 401 });
    });
    expect(screen.getByRole('heading', { name: 'Sign in to Compass' })).toBeInTheDocument();
  });

  it('shows the generic message on 401', async () => {
    vi.spyOn(authApi, 'me').mockRejectedValue(new ApiError(401, 'UNAUTHENTICATED', 'Please sign in.'));
    vi.spyOn(authApi, 'login').mockRejectedValue(new ApiError(401, 'UNAUTHENTICATED', 'Incorrect email or password.'));
    renderSignIn();
    fillAndSubmit();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Incorrect email or password.');
    expect(within(alert).getByRole('link', { name: 'Create an account' })).toHaveAttribute('href', '/register');
    await waitFor(() => expect(screen.getByLabelText('Password')).toHaveValue(''));
  });

  it('shows the lockout message with the remaining minutes on 429', async () => {
    vi.spyOn(authApi, 'me').mockRejectedValue(new ApiError(401, 'UNAUTHENTICATED', 'Please sign in.'));
    vi.spyOn(authApi, 'login').mockRejectedValue(
      new ApiError(429, 'LOCKED_OUT', 'Too many login attempts. Try again in 30 minutes.', {}, undefined, 600),
    );
    renderSignIn();
    fillAndSubmit();
    expect(await screen.findByRole('alert')).toHaveTextContent('Too many login attempts. Try again in 10 minutes.');
  });
});

describe('lockoutMessage', () => {
  it('rounds up to whole minutes', () => {
    expect(lockoutMessage(new ApiError(429, 'LOCKED_OUT', 'Too many login attempts. Try again in 30 minutes.', {}, undefined, 61)))
      .toBe('Too many login attempts. Try again in 2 minutes.');
    expect(lockoutMessage(new ApiError(429, 'LOCKED_OUT', 'Too many code requests. Try again in 30 minutes.', {}, undefined, 30)))
      .toBe('Too many code requests. Try again in 1 minute.');
  });
});
