import { createReadStream } from "node:fs";
import { stat } from "node:fs/promises";
import { GetObjectCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import type { Config } from "./config.js";

/** Where a build's files go; the key is the one learning named in the request. */
export interface ObjectStore {
  put(key: string, body: Uint8Array, contentType: string): Promise<void>;
  /** Uploads a file without reading it into memory (the MP4); resolves with its size in bytes. */
  putFile(key: string, path: string, contentType: string): Promise<number>;
  /** Reads an object whole (an instructor's voice sample); throws when it does not exist. */
  get(key: string): Promise<Uint8Array>;
}

/** The bucket learning uses (DigitalOcean Spaces): virtual-hosted addressing, not path style. */
export class S3Store implements ObjectStore {
  private readonly client: S3Client;

  constructor(private readonly settings: Config["s3"]) {
    this.client = new S3Client({
      region: settings.region,
      endpoint: settings.endpoint || undefined,
      forcePathStyle: settings.pathStyle,
      // S3-compatible stores do not all accept the SDK's default trailing checksum on a streamed body
      requestChecksumCalculation: "WHEN_REQUIRED",
      credentials: settings.accessKey && settings.secretKey ? { accessKeyId: settings.accessKey, secretAccessKey: settings.secretKey } : undefined,
    });
  }

  async put(key: string, body: Uint8Array, contentType: string): Promise<void> {
    await this.send(key, body, contentType);
  }

  async putFile(key: string, path: string, contentType: string): Promise<number> {
    const { size } = await stat(path);
    await this.send(key, createReadStream(path), contentType, size);
    return size;
  }

  async get(key: string): Promise<Uint8Array> {
    if (!this.settings.bucket) throw new Error("AWS_S3_BUCKET is not set");
    const out = await this.client.send(new GetObjectCommand({ Bucket: this.settings.bucket, Key: key }));
    if (!out.Body) throw new Error("the object has no body");
    return out.Body.transformToByteArray();
  }

  private async send(key: string, body: Uint8Array | NodeJS.ReadableStream, contentType: string, contentLength?: number) {
    if (!this.settings.bucket) throw new Error("AWS_S3_BUCKET is not set");
    await this.client.send(
      new PutObjectCommand({
        Bucket: this.settings.bucket,
        Key: key,
        Body: body as never,
        ContentType: contentType,
        ...(contentLength !== undefined ? { ContentLength: contentLength } : {}),
        ...(this.settings.acl ? { ACL: this.settings.acl as never } : {}),
      }),
    );
  }
}
