# Security and privacy

This is a personal, local-network-first Android kiosk. Do not expose the diagnostic HTTP port or a plaintext MQTT broker to the Internet. Use dedicated MQTT credentials, private broker networking and TLS when available. The optional HTTP diagnostic endpoint uses authentication but not encryption; leave disabled unless needed.

Never commit an HA token, MQTT password, PIN, real dashboard URL, broker credentials, secret config, private signing key or key password. Android stores MQTT credentials via AndroidKeyStore-backed encryption. Test values and example hostnames/addresses in documentation are not real deployments. Do not include credentials or private network details in issues or screenshots.

The established signing key and corresponding password must be kept separately outside the repository. Public APKs and public certificate fingerprints are safe to distribute; a private signing key is not. Only install APKs signed with the expected certificate from a trusted release source.

Report security vulnerabilities privately to the repository maintainer rather than posting exploit-ready details publicly. Physical device permissions and limitations are documented in docs/DEVICE_SETUP.md.
