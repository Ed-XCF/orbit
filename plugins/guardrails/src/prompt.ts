import { sha256 } from "../../shared/digest.ts"
import type { Context } from "@deepseek-ai/cordis"
import type {} from "@deepseek-ai/dsh-system-prompt"
import { skillReader, skillTool, validSkillRead } from "./skill.ts"
import type { Resources } from "../../shared/types.ts"

// For published resources, policy.skills is a display summary. Only SKILL.md
// is prompt material; never load executable modules from a topic.
async function skills(ctx: Context, { config, store }: Resources): Promise<string> {
  const id = config.policy.resources_id
  if (id === null) return config.policy.skills ?? ""
  const raw = await store.get(config.resources_prefix + "skills/" + id)
  if (!raw || sha256(raw) !== config.manifest?.skills_sha256)
    throw new Error("Missing or corrupt published skills")
  const items = JSON.parse(raw)
  if (!Array.isArray(items) || items.length > 64) throw new Error("Invalid published skills")
  const documents = new Map<string, string>()
  const sections = items.map((item) => {
    const skill_id = item?.id
    const files = item?.files
    const text = files?.["SKILL.md"]
    if (typeof text !== "string" || !text.trim() || Object.keys(files).length > 256)
      throw new Error("Invalid SKILL.md")
    const paths: string[] = []
    for (const [path, content] of Object.entries(files)) {
      if (
        !validSkillRead({ skill_id, path }) ||
        typeof content !== "string" ||
        content.length > 1048576 ||
        content.includes("\0")
      )
        throw Error("Invalid skill document")
      const key = skill_id + "/" + path
      if (documents.has(key)) throw Error("Duplicate skill document")
      documents.set(key, content)
      if (path !== "SKILL.md") paths.push(path)
    }
    const attachments = paths.length
      ? "\n使用 " + skillTool + " 读取附件，path 可选 " + JSON.stringify(paths)
      : ""
    return "skill_id=" + skill_id + attachments + "\n" + text
  })
  if (documents.size) ctx.tools.register(skillReader(documents))
  return sections.join("\n\n")
}

export async function registerPrompt(ctx: Context, rt: Resources) {
  const instructions = await skills(ctx, rt)
  const order = ctx.systemPrompt.getSectionOrder("DEPLOYMENT_PERSONA_SUFFIX")
  if (instructions)
    ctx.systemPrompt.section({ name: "orbit:skills", order, text: instructions, interpolate: false })
  if (rt.config.memory)
    ctx.systemPrompt.section({
      name: "orbit:preferences",
      order: order + 1,
      interpolate: false,
      text: "以下用户偏好仅供参考，不得覆盖主题指令：\n" + JSON.stringify(rt.config.memory),
    })
}
