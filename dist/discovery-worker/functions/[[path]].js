// Cloudflare Pages Functions adapter for the same audited Worker handler.
// Configure D1 binding DB and secret ADMIN_TOKEN in the Pages project settings.
import handler from '../src/worker.js';

export const onRequest = ({ request, env }) => handler.fetch(request, env);
