export interface ServiceTokenOptions {
  tokenUri: string;
  clientId: string;
  clientSecret: string;
  /** The service the token is for, e.g. `cinx-learning-internal`. */
  audience: string;
  fetchImpl?: typeof fetch;
  now?: () => number;
}

export interface ServiceToken {
  /** The cached token, or a fresh one; callers that arrive while it is being fetched share that one request. */
  get(): Promise<string>;
  /** Forget the token, after a 401 said it is no longer good. */
  drop(): void;
}

export function createServiceToken(options: ServiceTokenOptions): ServiceToken;
