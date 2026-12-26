import { createSign } from 'node:crypto';

// Sends a generic new-message notification through Firebase Cloud Messaging.
// The message content never leaves the clients, so the notification has no chat data.
export type PushResult = 'sent' | 'invalid' | 'failed';
export type PushSender = (deviceToken: string) => Promise<PushResult>;

export interface ServiceAccount {
  client_email: string;
  private_key: string;
  project_id: string;
}

export function parseServiceAccount(raw: string | undefined): ServiceAccount | null {
  if (!raw?.trim()) return null;
  try {
    const parsed = JSON.parse(raw);
    if (
      typeof parsed?.client_email !== 'string' ||
      typeof parsed?.private_key !== 'string' ||
      typeof parsed?.project_id !== 'string'
    ) {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

const base64url = (value: string | Buffer): string => Buffer.from(value).toString('base64url');

export function createFcmSender(account: ServiceAccount, client: typeof fetch = fetch): PushSender {
  let cached: { token: string; expiresAt: number } | null = null;

  async function accessToken(now: number): Promise<string> {
    if (cached && cached.expiresAt > now + 60_000) return cached.token;
    const iat = Math.floor(now / 1000);
    const header = base64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
    const claims = base64url(JSON.stringify({
      iss: account.client_email,
      scope: 'https://www.googleapis.com/auth/firebase.messaging',
      aud: 'https://oauth2.googleapis.com/token',
      iat,
      exp: iat + 3600,
    }));
    const signer = createSign('RSA-SHA256');
    signer.update(`${header}.${claims}`);
    const assertion = `${header}.${claims}.${base64url(signer.sign(account.private_key))}`;
    const response = await client('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion,
      }).toString(),
    });
    if (!response.ok) throw new Error(`FCM token request failed (${response.status})`);
    const json = await response.json() as { access_token?: string; expires_in?: number };
    if (typeof json.access_token !== 'string') throw new Error('FCM token missing');
    cached = { token: json.access_token, expiresAt: now + (Number(json.expires_in) || 3600) * 1000 };
    return cached.token;
  }

  return async (deviceToken: string): Promise<PushResult> => {
    try {
      const bearer = await accessToken(Date.now());
      const response = await client(
        `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(account.project_id)}/messages:send`,
        {
          method: 'POST',
          headers: { authorization: `Bearer ${bearer}`, 'content-type': 'application/json' },
          body: JSON.stringify({
            message: {
              token: deviceToken,
              notification: {
                title: 'PRIVORA',
                body: 'You have a new encrypted message.',
              },
              android: {
                priority: 'HIGH',
                notification: { channel_id: 'privora_messages', sound: 'default' },
              },
            },
          }),
        },
      );
      if (response.ok) return 'sent';
      const text = await response.text().catch(() => '');
      // FCM reports an unknown token after an app reinstall or token rotation.
      if (response.status === 404 || (response.status === 400 && /registration token/i.test(text))) {
        return 'invalid';
      }
      return 'failed';
    } catch {
      return 'failed';
    }
  };
}

export function createFcmSenderFromEnv(): PushSender | null {
  const account = parseServiceAccount(process.env.FIREBASE_SERVICE_ACCOUNT);
  return account ? createFcmSender(account) : null;
}
