// Who wrote, shared or asked for something. Only the server says that it was a maintainer's coding agent, from the
// grant it signed in with: `agentOf` is the maintainer it works for. A name that looks like one proves nothing.
const suffix = ' (agent)';

/** What the server records for a signed-in maintainer or their agent. Older pages and connectors only know `by`. */
export const signature = ({ login, delegated }) =>
  delegated ? { by: login + suffix, agentOf: login } : { by: login };

/** The maintainer an agent works for, or undefined when a person or Gather AI did it. */
export function agentOf(item) {
  if (item.agentOf) return item.agentOf;
  // Events from before `agentOf`. The server put this after a GitHub name, which can't contain it. An owner or
  // observer picks their own name, so theirs doesn't count.
  const maintainer = [item.role, item.requestedBy].includes('maintainer') || item.type === 'reinvite';
  return maintainer && item.by?.endsWith(suffix) ? item.by.slice(0, -suffix.length) : undefined;
}
export const agentName = (login) => login + '’s agent';
