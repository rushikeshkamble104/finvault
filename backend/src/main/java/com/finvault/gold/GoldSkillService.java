package com.finvault.gold;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
public class GoldSkillService {

    private static final String SKILL_BASE = "skills/gold-inventory-from-pdf/";

    private final GoldExcelService goldExcelService;

    public GoldSkillService(GoldExcelService goldExcelService) {
        this.goldExcelService = goldExcelService;
    }

    public Map<String, Object> getSkillPack() {
        Map<String, Object> pack = new LinkedHashMap<>();
        pack.put("skillName", "gold-inventory-from-pdf");
        pack.put("version", "2.0-buy-sell-zero-tolerance");
        pack.put("skillMd", readSkillText("SKILL.md"));
        pack.put("geminiInstructions", readSkillText("GEMINI_GEM_INSTRUCTIONS.md"));
        pack.put("chatGptInstructions", readSkillText("CHATGPT_CUSTOM_GPT_INSTRUCTIONS.md"));
        pack.put("openAiYaml", readSkillText("agents/openai.yaml"));
        return pack;
    }

    public byte[] buildSkillZipBundle() throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            writeZipText(zip, "gold-inventory-from-pdf/SKILL.md", readSkillText("SKILL.md"));
            writeZipText(zip, "gold-inventory-from-pdf/GEMINI_GEM_INSTRUCTIONS.md", readSkillText("GEMINI_GEM_INSTRUCTIONS.md"));
            writeZipText(zip, "gold-inventory-from-pdf/CHATGPT_CUSTOM_GPT_INSTRUCTIONS.md", readSkillText("CHATGPT_CUSTOM_GPT_INSTRUCTIONS.md"));
            writeZipText(zip, "gold-inventory-from-pdf/agents/openai.yaml", readSkillText("agents/openai.yaml"));

            byte[] template = goldExcelService.createTemplate();
            ZipEntry templateEntry = new ZipEntry("gold-inventory-from-pdf/gold_inventory_template.xlsx");
            zip.putNextEntry(templateEntry);
            zip.write(template);
            zip.closeEntry();

            zip.finish();
            return out.toByteArray();
        }
    }

    public String readSkillText(String relativePath) {
        ClassPathResource resource = new ClassPathResource(SKILL_BASE + relativePath);
        if (!resource.exists()) {
            return "";
        }
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private void writeZipText(ZipOutputStream zip, String entryName, String content) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        zip.putNextEntry(entry);
        zip.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
