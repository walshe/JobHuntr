package dev.jobhuntr.mcp;

import java.util.List;

import dev.jobhuntr.mcp.ToolGroup.Group;
import dev.jobhuntr.pack.PackBuilder;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** prepare_application (write group, design D10): build or rebuild a job's application pack now. */
@Component
public class PackTools {

	static final int MAX_NOTE_CHARS = 2000;

	private final PackBuilder builder;

	/** The tool's result (mcp-surface spec "prepare_application tool"). */
	public record Prepared(String folder, List<String> files, String cvVariant, String headline, String coverNote,
			List<String> warnings) {
	}

	public PackTools(PackBuilder builder) {
		this.builder = builder;
	}

	@ToolGroup(Group.WRITE)
	@McpTool(name = "prepare_application", title = "Prepare application", description = """
			Build or rebuild the application pack for one job, whatever its status: a copy of the user's CV \
			with the headline's role suited to the job (.docx, and .pdf when LibreOffice is installed), a \
			short cover note, job.md and pack.json, in a folder under the applications directory. The \
			user's own CV files are only read, never changed. A rebuild replaces the files the previous \
			build generated and keeps any other file in the folder. The server drafts the note with its \
			LLM and checks that it only claims skills found in the user's CV snapshot or profile; pass \
			cover_note to save your own note instead (it is written as given, and problems come back as \
			warnings). A note saved that way is kept by later rebuilds that pass no cover_note. Returns \
			{folder, files, cv_variant, headline, cover_note, warnings}; read the \
			warnings to the user.""",
			annotations = @McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false,
					openWorldHint = true))
	public CallToolResult prepareApplication(
			@McpToolParam(description = "Job id from search_jobs: jp_ plus six lowercase letters or digits.") String id,
			@McpToolParam(required = false, description = """
					Name of a CV variant from the profile (profile://me lists them). Default: the variant \
					most similar to the posting.""") String cv_variant,
			@McpToolParam(required = false, description = """
					A cover note to save as cover-note.md, at most 2000 characters, plain text. Default: \
					the user's own note if one was saved before, otherwise drafted by the server.""") String cover_note) {
		return ToolResults.run("prepare_application", () -> {
			if (id == null || id.isBlank()) {
				throw new ToolInputException("id is required: a job id from search_jobs (jp_ plus six characters).");
			}
			String note = cover_note == null || cover_note.isBlank() ? null : cover_note; // written exactly as given
			if (note != null && note.length() > MAX_NOTE_CHARS) {
				throw new ToolInputException("cover_note is " + note.length() + " characters; at most "
						+ MAX_NOTE_CHARS + " are allowed. A cover note should be short.");
			}
			String variant = cv_variant == null || cv_variant.isBlank() ? null : cv_variant.strip();
			try {
				PackBuilder.Result r = builder.build(id.strip(), variant, note);
				return new Prepared(r.folder().toString(), r.files(), r.cvVariant(), r.headline(), r.coverNote(),
						r.warnings());
			}
			catch (PackBuilder.PackException e) {
				throw new ToolInputException(e.getMessage());
			}
		});
	}

}
