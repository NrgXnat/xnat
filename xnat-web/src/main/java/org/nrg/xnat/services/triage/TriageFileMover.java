
//Author: James Dickson <james@radiologics.com>
package org.nrg.xnat.services.triage;

import com.google.common.collect.ListMultimap;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.nrg.action.ActionException;
import org.nrg.action.ClientException;
import org.nrg.xdat.XDAT;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.XftItemEventI;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xft.utils.UnsafePathException;
import org.nrg.xnat.helpers.file.StoredFile;
import org.nrg.xnat.helpers.resource.XnatResourceInfo;
import org.nrg.xnat.helpers.resource.direct.ResourceModifierA;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.helpers.uri.URIManager.DataURIA;
import org.nrg.xnat.helpers.uri.UriParserUtils;
import org.nrg.xnat.helpers.uri.archive.ResourceURII;
import org.restlet.data.Status;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * @author james
 *
 */

@Service
@Slf4j
public class TriageFileMover implements Mover {
	final String MANIFEST = ".manifest";
	
	public TriageFileMover(){ }
	
	/**
	 * Gets the file or folder that a triage URI names. It has to be inside the resources folder of the URI's project
	 * in the triage folder, and the project has to be given by a plain ID.
	 *
	 * @return The file or folder, or null when the URI names something else.
	 */
	@Override
	public File getSource(UserI user, DataURIA src) {
		final Map<String, Object> properties = src.getProps();
		final String              project    = (String) properties.get(URIManager.PROJECT_ID);
		final String              resource   = (String) properties.get(URIManager.XNAME);
		final String              remainder  = (String) properties.get(UriParserUtils._REMAINDER);
		try {
			if (StringUtils.isBlank(project) || StringUtils.containsAny(project, '/', '\\', '\0') || StringUtils.equalsAny(project, ".", "..") || resource == null) {
				throw new UnsafePathException("The URI doesn't name a project and a resource.");
			}
			final File resources = Path.of(TriageUtils.getTriageProjectPath(project), "resources").toFile();
			return FileUtils.resolveWithin(resources, remainder == null ? resource : resource + File.separator + remainder);
		} catch (UnsafePathException | InvalidPathException e) {
			log.warn("Refused the triage source {}: {}", src.getUri(), e.getMessage());
			return null;
		}
	}

	@Override
	public List<String> move(UserI user,Integer eventId,Boolean overwrite,ListMultimap<String,Object> params,DataURIA src,ResourceURII dest,EventMetaI ci) throws Exception{
		final File srcF = this.getSource(user, src);
		if (srcF == null) {
			throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "The source is not a quarantined file or folder of the project.");
		}
		final String label    = dest.getResourceLabel();
		final String type     = (String) dest.getProps().get(URIManager.TYPE);
		final String filePath = getDestinationPath(dest, label, type);

		// The last addFile() argument is "extract": approving a quarantined file stores it as it is, overwrite or not.
		final List<String> duplicates;
		if (srcF.isDirectory()) {
			duplicates = buildResourceModifier(user, dest, overwrite, type, ci).addFile(
					org.apache.commons.io.FileUtils.listFiles(srcF, null, true).stream().filter(file -> !StringUtils.equals(file.getName(), MANIFEST)).map(file -> new StoredFile(file, overwrite)).collect(Collectors.toList()),
					label,
					type,
					filePath,
					this.buildResourceInfo(user, params, ci),
					false);
			if (duplicates.isEmpty()) {
				cleanup(srcF);
			}
		} else {
			duplicates = this.buildResourceModifier(user,dest,overwrite,type,ci).addFile(
					Collections.singletonList(new StoredFile(srcF, overwrite)),
					label,
					type,
					filePath,
					this.buildResourceInfo(user,params,ci),
					false);
		}
		XDAT.triggerXftItemEvent(dest.getProject(), XftItemEventI.UPDATE);
		return duplicates;
	}

	/**
	 * Gets the path inside the destination resource that the files are put at, as the destination URI gives it, or
	 * null for the resource's own folder. The files have to stay inside the resource: the resource's label and type,
	 * which name folders, can't be <b>.</b> or <b>..</b>, and the path, without the slash it starts with, can't start
	 * at the root of the file system or have a <b>..</b> part.
	 *
	 * @param dest  The destination URI.
	 * @param label The destination resource's label.
	 * @param type  The destination resource's type.
	 *
	 * @return The path inside the resource, or null.
	 *
	 * @throws ClientException When the label, the type or the path leads out of the resource.
	 */
	private static String getDestinationPath(final ResourceURII dest, final String label, final String type) throws ClientException {
		for (final String name : new String[]{label, type}) {
			if (StringUtils.equalsAny(name, ".", "..") || StringUtils.containsAny(name, '/', '\\', '\0')) {
				throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "The destination resource is not valid.");
			}
		}
		// A backslash is a folder separator where the file is stored, so the path is checked with it as one.
		final String filePath = StringUtils.replaceChars(dest.getResourceFilePath(), '\\', '/');
		if (filePath == null || StringUtils.equals(filePath, "/")) {
			return null;
		}
		try {
			final Path path = Path.of(StringUtils.removeStart(filePath, "/"));
			if (!path.isAbsolute() && StreamSupport.stream(path.spliterator(), false).noneMatch(part -> part.toString().equals(".."))) {
				return filePath;
			}
		} catch (InvalidPathException ignored) {
			// Refused below.
		}
		throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "The destination path is not valid.");
	}

	/**
	 * Removes what is left of a quarantined folder once its files are stored: the manifest and the empty folders. The
	 * stored files are already gone by then. Any other file, such as one that was changed or added while the folder was
	 * being approved, wasn't stored, so it is kept, with the manifest.
	 */
	@Override
	public void cleanup(File srcF) throws IOException {
		final Path       folder = (srcF.getName().endsWith("files") ? srcF.getParentFile() : srcF).toPath();
		final List<Path> contents;
		try (final Stream<Path> walk = Files.walk(folder)) {
			contents = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
		}
		final List<Path> files = contents.stream().filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).collect(Collectors.toList());
		if (files.stream().anyMatch(path -> !MANIFEST.equals(path.getFileName().toString()))) {
			log.warn("Kept the quarantined folder {}: it still has files that weren't stored", folder);
			return;
		}
		for (final Path manifest : files) {
			FileUtils.MoveToCache(manifest.toFile());
		}
		for (final Path path : contents) {
			try {
				if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
					Files.delete(path);
				}
			} catch (DirectoryNotEmptyException e) {
				log.warn("Kept the quarantined folder {}: a file was added to it", path);
			}
		}
	}

    /* (non-Javadoc)
	 * @see org.nrg.xnat.helpers.move.Mover#buildResourceInfo(org.nrg.xft.event.EventMetaI)
	 */
    @Override
	public XnatResourceInfo buildResourceInfo(final UserI user, final ListMultimap<String, Object> params, final EventMetaI ci) {
    	return TriageUtils.buildResourceInfo(user, params, ci);
	}

    @Override
	public ResourceModifierA buildResourceModifier(final UserI user, final ResourceURII arcURI, final boolean overwrite, final String type, final EventMetaI ci) throws ActionException {
		return TriageUtils.buildResourceModifier(user, arcURI, overwrite, type, ci);
	}
}
	