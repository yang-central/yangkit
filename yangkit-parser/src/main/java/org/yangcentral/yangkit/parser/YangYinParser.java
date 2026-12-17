package org.yangcentral.yangkit.parser;

import org.dom4j.Document;
import org.dom4j.DocumentException;
import org.dom4j.io.SAXReader;
import org.yangcentral.yangkit.base.Yang;
import org.yangcentral.yangkit.base.YangBuiltinKeyword;
import org.yangcentral.yangkit.base.YangElement;
import org.yangcentral.yangkit.model.api.LenientValidationOptions;
import org.yangcentral.yangkit.model.api.schema.*;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationContext;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationFile;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.SubModule;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;
import org.yangcentral.yangkit.register.YangStatementImplRegister;
import org.yangcentral.yangkit.register.YangStatementRegister;
import org.yangcentral.yangkit.utils.file.FileUtil;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class YangYinParser {
   static {
      YangStatementImplRegister.registerImpl();
   }

   /**
    * Experimental read-only compiler. Unsupported constructs are
    * rejected with SchemaCompilationException, never silently dropped or expanded.
    * Input ownership follows parse(InputStream, String, YangSchemaContext).
    */
   public static YangSchemaContext compileReadOnly(InputStream yang, String source)
           throws YangParserException, IOException, DocumentException {
      DeclarationContext declarations = new DeclarationContext();
      parse(yang, source, declarations);
      return declarations.compile();
   }

   /** Compile one file or a directory of YANG modules, without resolving external files. */
   public static YangSchemaContext compileReadOnly(File source)
           throws YangParserException, IOException, DocumentException {
      DeclarationContext declarations = new DeclarationContext();
      for (File file : readOnlyFiles(source)) {
         try (InputStream input = new FileInputStream(file)) {
            parse(input, file.getAbsolutePath(), declarations);
         }
      }
      return declarations.compile();
   }

   private static List<File> readOnlyFiles(File source) {
      List<File> files = getYangFiles(source);
      if (files.isEmpty() || files.stream().anyMatch(file -> !file.getName().endsWith(".yang"))) {
         throw new SchemaCompilationException(SchemaCompilationException.Reason.UNSUPPORTED,
                 "Expected .yang sources at " + source);
      }
      files.sort(Comparator.comparing(File::getAbsolutePath));
      return files;
   }

   /** Reuse detached declarations while resolving every dependency in this invocation. */
   public static YangSchemaContext compileReadOnly(File source, YangSourceRepository repository)
           throws IOException, YangParserException {
      Objects.requireNonNull(repository, "repository");
      Objects.requireNonNull(source, "source");
      long generation = YangStatementRegister.getInstance().getGeneration();
      Map<String, DeclarationFile.Input> inputs = new LinkedHashMap<>();
      for (File file : readOnlyFiles(source)) {
         String name = file.getAbsolutePath();
         inputs.put(name, repository.load(name, Files.readAllBytes(file.toPath()), generation));
      }
      return compile(inputs, repository, generation);
   }

   /** Read a single UTF-8 YANG stream. As with parse, this method closes the input. */
   public static YangSchemaContext compileReadOnly(InputStream input, String source, YangSourceRepository repository)
           throws IOException, YangParserException {
      Objects.requireNonNull(repository, "repository");
      Objects.requireNonNull(input, "input");
      Objects.requireNonNull(source, "source");
      long generation = YangStatementRegister.getInstance().getGeneration();
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (InputStream stream = input) {
         byte[] block = new byte[8192];
         int count;
         while ((count = stream.read(block)) != -1) bytes.write(block, 0, count);
      }
      Map<String, DeclarationFile.Input> inputs = new LinkedHashMap<>();
      inputs.put(source, repository.load(source, bytes.toByteArray(), generation));
      return compile(inputs, repository, generation);
   }

   /** Source names determine diagnostics and parse-result keys, not cache identity. */
   public static YangSchemaContext compileReadOnly(Map<String, String> sources, YangSourceRepository repository)
           throws IOException, YangParserException {
      Objects.requireNonNull(repository, "repository");
      Objects.requireNonNull(sources, "sources");
      long generation = YangStatementRegister.getInstance().getGeneration();
      Map<String, DeclarationFile.Input> inputs = new LinkedHashMap<>();
      for (Map.Entry<String, String> entry : sources.entrySet()) {
         String name = entry.getKey();
         inputs.put(name, repository.load(name, entry.getValue().getBytes(StandardCharsets.UTF_8), generation));
      }
      return compile(inputs, repository, generation);
   }

   private static YangSchemaContext compile(Map<String, DeclarationFile.Input> inputs, YangSourceRepository repository,
                                            long generation) throws IOException {
      YangSchemaContext schema = repository.compile(inputs, generation);
      checkRegistry(generation);
      return schema;
   }

   private static void checkRegistry(long generation) {
      if (generation != YangStatementRegister.getInstance().getGeneration()) {
         throw new ConcurrentModificationException("Statement registry changed during compilation");
      }
   }

   /** Load UTF-8 YANG into a fresh editable context. Call validate() as with parse(File). */
   public static YangSchemaContext parseWithRepository(File source, YangSourceRepository repository)
           throws IOException, YangParserException {
      Objects.requireNonNull(repository, "repository");
      Objects.requireNonNull(source, "source");
      YangStatementRegister register = YangStatementRegister.getInstance();
      long generation = register.getGeneration();
      YangSchemaContext context = register.getSchemeContextInstance();
      context.setValidationOptions(LenientValidationOptions.STRICT);
      List<File> files = getYangFiles(source);
      if (files.isEmpty()) throw new IOException("No YANG files at " + source);
      for (File file : files) {
         String name = file.getAbsolutePath();
         if (!name.endsWith(".yang")) throw new IOException("Expected UTF-8 YANG at " + name);
         DeclarationFile.Input syntax = repository.load(name, Files.readAllBytes(file.toPath()), generation, true);
         addElements(context, name, syntax.text(), syntax.instantiate(name), false);
      }
      checkRegistry(generation);
      return context;
   }

   static DeclarationFile.Input parseDeclaration(InputStream stream, String id, boolean editable) throws IOException, YangParserException {
      String text = readString(stream, true);
      return new DeclarationFile.Input(text, parseYang(text, id), editable);
   }

   private static List<YangElement> parseYang(String text, String name) throws YangParserException {
      YangParserEnv env = new YangParserEnv();
      env.setYangStr(text);
      env.setFilename(name);
      env.setCurPos(0);
      return new YangParser().parseYang(text, env);
   }

   /** Compile in-memory YANG texts keyed by source name. */
   public static YangSchemaContext compileReadOnly(Map<String, String> sources)
           throws YangParserException, IOException, DocumentException {
      DeclarationContext declarations = new DeclarationContext();
      for (Map.Entry<String, String> source : sources.entrySet()) {
         parse(new ByteArrayInputStream(source.getValue().getBytes(StandardCharsets.UTF_8)),
                 source.getKey(), declarations);
      }
      return declarations.compile();
   }

   // -------------------------------------------------------------------------
   // YANG Library (RFC 8525) entry-points
   // -------------------------------------------------------------------------

   /**
    * Load a {@link YangSchemaContext} from a YANG Library XML file (RFC 8525)
    * and a directory of YANG/YIN module files.
    *
    * <p>Module files are resolved first from {@code <location>} entries in the
    * yang-library XML (only {@code file://} URIs are supported), and then by
    * searching {@code yangSearchPath} for files named
    * {@code module-name@revision.yang} or {@code module-name.yang}.
    *
    * @param xmlFile        RFC 8525 yang-library XML file
    * @param yangSearchPath directory containing the .yang/.yin module files
    * @return populated, unvalidated {@link YangSchemaContext}
    * @throws DocumentException   if the XML cannot be parsed
    * @throws IOException         if a module file cannot be read
    * @throws YangParserException if a YANG module is syntactically invalid
    */
   public static YangSchemaContext parseFromYangLibrary(File xmlFile, File yangSearchPath)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlFile, yangSearchPath);
   }

   public static YangSchemaContext parseFromYangLibrary(
           File xmlFile, File yangSearchPath, LenientValidationOptions validationOptions)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlFile, yangSearchPath, validationOptions);
   }

   /**
    * Load a {@link YangSchemaContext} from a YANG Library XML stream (RFC 8525)
    * and a directory of YANG/YIN module files.
    *
    * @param xmlStream      RFC 8525 yang-library XML as a stream
    * @param yangSearchPath directory containing the .yang/.yin module files
    * @return populated, unvalidated {@link YangSchemaContext}
    */
   public static YangSchemaContext parseFromYangLibrary(InputStream xmlStream, File yangSearchPath)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlStream, yangSearchPath);
   }

   public static YangSchemaContext parseFromYangLibrary(
           InputStream xmlStream, File yangSearchPath, LenientValidationOptions validationOptions)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlStream, yangSearchPath, validationOptions);
   }

   /**
    * Convenience overload accepting path strings.
    *
    * @param xmlFilePath    path to the RFC 8525 yang-library XML file
    * @param yangSearchPath path to the directory containing .yang/.yin files
    * @return populated, unvalidated {@link YangSchemaContext}
    */
   public static YangSchemaContext parseFromYangLibrary(String xmlFilePath, String yangSearchPath)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlFilePath, yangSearchPath);
   }

   public static YangSchemaContext parseFromYangLibrary(
           String xmlFilePath, String yangSearchPath, LenientValidationOptions validationOptions)
           throws DocumentException, IOException, YangParserException {
      return YangLibraryParser.parse(xmlFilePath, yangSearchPath, validationOptions);
   }

   // -------------------------------------------------------------------------

   /**
    * parse yang modules from a list of yang file
    * @param yangFiles
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */
   public static YangSchemaContext parse(List<File> yangFiles) throws IOException, YangParserException, DocumentException {
      if (null == yangFiles) {
         return null;
      } else {
         YangSchemaContext schemaContext = YangStatementRegister.getInstance().getSchemeContextInstance();
         return parse(yangFiles, schemaContext);
      }
   }

   private static List<File> getYangFiles(List<File> files) {
      List<File> yangFiles = new ArrayList<>();
      if (null == files) {
         return yangFiles;
      }

      for (File file : files) {
         yangFiles.addAll(getYangFiles(file));
      }

      return yangFiles;
   }

   private static List<File> getYangFiles(File dir) {
      List<File> yangFiles = new ArrayList<>();
      if (dir.isFile()) {
         if (dir.getName().endsWith(".yang") || dir.getName().endsWith(".yin")) {
            yangFiles.add(dir);
         }

         return yangFiles;
      }
      File[] files = dir.listFiles();
      if (null != files && files.length != 0) {
         for(File file :files) {
            yangFiles.addAll(getYangFiles(file));
         }
      }
      return yangFiles;
   }

   /**
    * parse yang modules from yang directory file
    * @param yangDir yang directory file
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(File yangDir) throws IOException, YangParserException, DocumentException {
      return parse(yangDir, LenientValidationOptions.STRICT);
   }

   public static YangSchemaContext parse(File yangDir, LenientValidationOptions validationOptions)
           throws IOException, YangParserException, DocumentException {
      List<File> files = getYangFiles(yangDir);
      YangSchemaContext context = YangStatementRegister.getInstance().getSchemeContextInstance();
      context.setValidationOptions(validationOptions);
      return parse(files, context);
   }

   /**
    * parse yang modules from a directory file
    * @param yangDir yang directory file
    * @param context yang schema context
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(File yangDir, YangSchemaContext context) throws IOException, YangParserException, DocumentException {
      List<File> files = getYangFiles(yangDir);
      return parse(files, context);
   }

   /**
    * parse yang modules from a directory
    * @param yangDir a directory contains yang/yin modules
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(String yangDir) throws IOException, YangParserException, DocumentException {
      File dir = new File(yangDir);
      return parse(dir);
   }

   /**
    * parse yang modules from a directory with a dependency directory and capabilities
    * @param yangDir directory contains yang/yin modules
    * @param dependency directory contains yang/yin modules for dependency
    * @param capabilities capabilities xml like NETCONF capabilities
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */
   public static YangSchemaContext parse(String yangDir, String dependency, String capabilities) throws IOException, YangParserException, DocumentException {
      YangSchemaContext schemaContext = parse(yangDir, capabilities);
      if (dependency != null) {
         YangSchemaContext dependencyContext = parse(dependency);

         for (Module depModule : dependencyContext.getModules()) {
            schemaContext.addImportOnlyModule(depModule);
         }

         for (Map.Entry<String, List<YangElement>> entry: dependencyContext.getParseResult().entrySet()) {
            if (!schemaContext.getParseResult().containsKey(entry.getKey())) {
               schemaContext.getParseResult().put(entry.getKey(),entry.getValue());
            }
         }
      }

      return schemaContext;
   }

   /**
    * parse yang modules from a directory and with capabilities
    * @param yangDir  a directory contains yang/yin modules
    * @param capabilities capabilities xml like NETCONF capabilities
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(String yangDir, String capabilities) throws IOException, YangParserException, DocumentException {
      CapabilityParser capabilityParser = new CapabilityParser(capabilities);
      List<Capability> capabilityList = capabilityParser.parse();
      return parse(yangDir,capabilityList);
   }
   /**
    * parse yang modules from a directory and with capabilities
    * @param yangDir  a directory contains yang/yin modules
    * @param capabilityList capabilities
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(String yangDir, List<Capability> capabilityList) throws IOException, YangParserException, DocumentException {
      YangSchemaContext schemaContext = parse(yangDir);
      schemaContext.buildDependencies();
      if (capabilityList != null) {
         schemaContext = filter(schemaContext,capabilityList);
      }

      return schemaContext;
   }

   private static Map<ModuleId,Module> searchDependencyChain(YangSchemaContext schemaContext,Module module){
      Map<ModuleId,Module> moduleMap = new HashMap<>();
      List<Module> dependencies = module.getDependencies();
      for(Module dependency: dependencies){
         Optional<Module> moduleOp = schemaContext.getModule(dependency.getModuleId());
         if(!moduleOp.isPresent()){
            //if not found, add
            moduleMap.putIfAbsent(dependency.getModuleId(),dependency);
         }
         moduleMap.putAll(searchDependencyChain(schemaContext,dependency));
      }
      return moduleMap;
   }

   public static YangSchemaContext filter(@Nonnull YangSchemaContext schemaContext, @Nonnull List<Capability> capabilityList){
      List<Module> unMatchedModules = new ArrayList<>();
      ModuleSet moduleSet = CapabilityParser.toModuleSet(capabilityList);

      List<Module> importOnlyModules = new ArrayList<>();
      for (Module module : schemaContext.getModules()) {
         if(moduleSet.getModule(module.getModuleId()) != null){
            continue;
         }
         if(moduleSet.getImportOnlyModule(module.getModuleId()) != null){
            importOnlyModules.add(module);
            continue;
         }

         if (module instanceof SubModule) {
            SubModule subModule = (SubModule) module;
            YangStatement belongsTo = subModule.getSubStatement(YangBuiltinKeyword.BELONGSTO.getQName()).get(0);
            String mainModuleName = belongsTo.getArgStr();
            YangModuleDescription yangModuleDescription = moduleSet.getModule(mainModuleName);
            if (yangModuleDescription != null) {
               yangModuleDescription.addSubModule(subModule.getModuleId());
               continue;
            }
            yangModuleDescription = moduleSet.getImportOnlyModule(mainModuleName);
            if (yangModuleDescription != null) {
               yangModuleDescription.addSubModule(subModule.getModuleId());
               importOnlyModules.add(module);
               continue;
            }
         }

         unMatchedModules.add(module);
      }

      for (Module unMatchedModule : unMatchedModules) {
         schemaContext.removeModule(unMatchedModule.getModuleId());
      }
      for (Module importOnlyModule : importOnlyModules) {
         schemaContext.removeModule(importOnlyModule.getModuleId());
         schemaContext.addImportOnlyModule(importOnlyModule);
      }

      Map<ModuleId,Module> moduleMap = new HashMap<>();
      for (Module module : schemaContext.getModules()){
         moduleMap.putAll(searchDependencyChain(schemaContext,module));
      }

      Iterator<Map.Entry<ModuleId,Module>> it = moduleMap.entrySet().iterator();
      while (it.hasNext()){
         Map.Entry<ModuleId,Module> entry = it.next();
         schemaContext.addImportOnlyModule(entry.getValue());
         moduleSet.addImportOnlyModule(new YangModuleDescription(entry.getValue().getModuleId()));
      }

      YangSchema yangSchema = schemaContext.getYangSchema();
      if (yangSchema == null) {
         yangSchema = new YangSchema();
         schemaContext.setYangSchema(yangSchema);
      }

      yangSchema.addModuleSet(moduleSet);
      return  schemaContext;
   }

   /**
    * parse yang modules from a directory
    * @param yangDir a directory contains yang/yin modules
    * @param context yang schema context
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(String yangDir, YangSchemaContext context) throws IOException, YangParserException, DocumentException {
      File dir = new File(yangDir);
      return parse(dir, context);
   }

   private static String readString(InputStream input, boolean strictUtf8) throws IOException {
      // CharsetDecoder reports malformed bytes by default. Preserve the
      // original editable parser's platform charset and replacement behavior.
      try (BufferedReader reader = new BufferedReader(strictUtf8
              ? new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder())
              : new InputStreamReader(input, Charset.defaultCharset()))) {
         StringBuilder text = new StringBuilder();
         String line;
         while ((line = reader.readLine()) != null) text.append(line).append('\n');
         return text.toString();
      }
   }

   /**
    * parse YANG module from inputStream, not import-only
    * @param inputStream
    * @param moduleInfo
    * @param context
    * @return
    * @throws YangParserException
    * @throws IOException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(InputStream inputStream,
                                         String moduleInfo,
                                         @Nullable YangSchemaContext context)
           throws YangParserException, IOException, DocumentException {
      return parse(inputStream,moduleInfo,true,false,context);
   }

   /**
    * parse YANG/YIN module from inputStream
    * @param inputStream  the candidate input stream
    * @param moduleInfo  the description of the module, it often indicates the position information and module information
    *                    for example, "ftp://10.1.1.1/ietf-interfaces@2019-07-31"
    *                    or "C:\documents\yang\ietf-interfaces@2019-07-31.yang"
    * @param isYang
    * @param importOnly
    * @param context
    * @return
    * @throws YangParserException
    * @throws IOException
    * @throws DocumentException
    */
   public static YangSchemaContext parse(InputStream inputStream,
                                         String moduleInfo,
                                         boolean isYang,
                                         boolean importOnly,
                                         @Nullable YangSchemaContext context)
           throws YangParserException, IOException, DocumentException {
      List<YangElement> yangElements;
      if(null == context){
         context = YangStatementRegister.getInstance().getSchemeContextInstance();
      }

      String yangString = "";
      if (isYang) {
         yangString = readString(inputStream, context instanceof DeclarationContext);
         yangElements = parseYang(yangString, moduleInfo);
      } else {
         YinParser yinParser = new YinParser(moduleInfo);
         SAXReader reader = SAXReader.createDefault();
         Document document = reader.read(inputStream);
         yangElements = yinParser.parse(document);
      }

      return addElements(context, moduleInfo, yangString, yangElements, importOnly);
   }

   private static YangSchemaContext addElements(YangSchemaContext context, String moduleInfo, String yangString,
                                                List<YangElement> yangElements, boolean importOnly) {
      if(yangElements == null || yangElements.isEmpty()){
         return context;
      }
      context.getParseResult().put(moduleInfo, yangElements);
      for(YangElement yangElement: yangElements){
         if(yangElement instanceof Module){
            Module module = (Module) yangElement;
            module.setOriginalString(yangString);
            if(context.getYangSchema() != null){
               YangSchema yangSchema = context.getYangSchema();
               String revision = null;
               List<YangStatement> revisions = module.getSubStatement(YangBuiltinKeyword.REVISION.getQName());
               if(!revisions.isEmpty()){
                  revision = revisions.get(0).getArgStr();
               }
               if (!yangSchema.match(new ModuleId(module.getArgStr(),revision))){
                  continue;
               }
            }
            if(importOnly){
               context.addImportOnlyModule(module);
            } else {
               context.addModule(module);
            }

            break;
         }
      }
      return context;
   }

   /**
    * parse yang modules from a list of files
    * @param files a list of files
    * @param context yang schema context
    * @return yang schema context
    * @throws IOException
    * @throws YangParserException
    * @throws DocumentException
    */

   public static YangSchemaContext parse(List<File> files, YangSchemaContext context)
           throws IOException, YangParserException, DocumentException {
      List<File> yangFiles = getYangFiles(files);

      for (File yangFile : yangFiles){
         context = parse(new FileInputStream(yangFile), yangFile.getAbsolutePath(),
                 yangFile.getName().endsWith(Yang.YANG_SUFFIX),false,context);
      }

      return context;
   }
}
