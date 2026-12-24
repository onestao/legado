import com.google.gson.Gson;
import io.legado.app.help.knowledge.KnowledgeDraft;
import io.legado.app.help.knowledge.KnowledgeImportParser;
import io.legado.app.help.knowledge.KnowledgeVoiceReview;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Run on an isolated computer against private inputs; only emit aggregate counts. */
public final class KnowledgeFixtureProbe {
    public static void main(String[] files) throws Exception {
        for (String arg : files) {
            Path path = Path.of(arg);
            if (Files.size(path) > 12L * 1024 * 1024) {
                throw new IllegalArgumentException("Fixture larger than parser limit");
            }
            KnowledgeDraft draft = KnowledgeImportParser.INSTANCE.parse(
                    Files.readAllBytes(path), path.getFileName().toString(), "");
            var ids = new HashSet<List<String>>();
            for (KnowledgeVoiceReview voice : draft.getVoiceReviews()) {
                ids.add(List.of(voice.getVoice().getEngine(), voice.getVoice().getVoiceId(),
                        voice.getVoice().getMode()));
            }
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("file", path.getFileName().toString());
            counts.put("roles", draft.getRoles().size());
            counts.put("relations", draft.getRelations().size());
            counts.put("voiceReviews", draft.getVoiceReviews().size());
            counts.put("distinctVoiceIdentities", ids.size());
            counts.put("issues", draft.getIssues().size());
            System.out.println(new Gson().toJson(counts));
        }
    }
}
