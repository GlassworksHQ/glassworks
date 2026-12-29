// The pinned examples use bare IDs in entity, action targets and a graph's entities list.
// Keep their original formatting, comments, anchors and aliases. Never parse visitor text as YAML.
const reference = /^( *(?:(?:- )?entity(?:_id)?: |- ))([a-z_]+\.[a-z0-9_]+)$/gm;
const validId = /^[a-z][a-z0-9_]*\.[a-z0-9]+(?:_[a-z0-9]+)*$/;

export function dashboardIds(yaml: string) {
  return [...new Set(Array.from(yaml.matchAll(reference), match => match[2]))].sort();
}

export function inventory(text: string) {
  const ids = text.split("\n").map(line => line.trim().split(/\s+/, 1)[0]);
  return [...new Set(ids.filter(id => validId.test(id)))].sort();
}

export const domain = (id: string) => id.split(".")[0];

export function suggest(example: string, ids: string[]) {
  if (ids.includes(example)) return [example];
  const name = example.split(".")[1];
  return ids.filter(id => domain(id) === domain(example) && ("_" + id.split(".")[1] + "_").includes("_" + name + "_"));
}

export function adapt(yaml: string, choices: Record<string, string>) {
  return yaml.replace(reference, (line, prefix, example) => {
    const id = choices[example];
    return id && validId.test(id) && domain(id) === domain(example) ? prefix + id : line;
  });
}
