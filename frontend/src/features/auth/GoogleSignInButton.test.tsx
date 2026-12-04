import { render, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { GoogleSignInButton } from './GoogleSignInButton';

afterEach(() => {
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

it('initializes Google once and delivers credentials to the current sign-in page', async () => {
  type AccountsId = NonNullable<Window['google']>['accounts']['id'];
  const initialize = vi.fn<AccountsId['initialize']>();
  const renderButton = vi.fn<AccountsId['renderButton']>();
  vi.stubEnv('VITE_GOOGLE_CLIENT_ID', 'test-client');
  vi.stubGlobal('google', { accounts: { id: { initialize, renderButton } } });

  const firstHandler = vi.fn();
  const firstMount = render(<GoogleSignInButton onCredential={firstHandler} />);
  await waitFor(() => expect(renderButton).toHaveBeenCalledTimes(1));
  const callback = initialize.mock.calls[0]![0].callback;
  callback({ credential: 'first' });
  expect(firstHandler).toHaveBeenCalledWith('first');

  firstMount.unmount();
  callback({ credential: 'while-unmounted' });
  expect(firstHandler).toHaveBeenCalledTimes(1);

  const secondHandler = vi.fn();
  render(<GoogleSignInButton onCredential={secondHandler} />);
  await waitFor(() => expect(renderButton).toHaveBeenCalledTimes(2));
  callback({ credential: 'second' });
  expect(initialize).toHaveBeenCalledTimes(1);
  expect(secondHandler).toHaveBeenCalledWith('second');
});
