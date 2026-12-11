package tsdb.remote;

import static tsdb.util.AssumptionCheck.throwNull;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.tinylog.Logger;

import com.opencsv.CSVWriter;

import tsdb.ConfigLoader;
import tsdb.GeneralStation;
import tsdb.Station;
import tsdb.TsDB;
import tsdb.TsDBFactory;
import tsdb.VirtualPlot;
import tsdb.component.LoggerType;
import tsdb.component.Region;
import tsdb.component.Sensor;
import tsdb.component.SourceEntry;
import tsdb.graph.QueryPlan;
import tsdb.graph.QueryPlanGenerators.QualitySettings;
import tsdb.graph.node.Node;
import tsdb.iterator.CollectingAggregator;
import tsdb.iterator.DayCollectingAggregator;
import tsdb.iterator.EvaluatingAggregationIterator;
import tsdb.iterator.MonthCollectingAggregator;
import tsdb.iterator.WeekCollectingAggregator;
import tsdb.iterator.YearCollectingAggregator;
import tsdb.run.ConsoleRunner;
import tsdb.run.command.ClearMasks;
import tsdb.run.command.LoadMasks;
import tsdb.run.command.LoadMasks.MaskType;
import tsdb.streamdb.StreamIterator;
import tsdb.util.AbstractTable.ColumnReaderString;
import tsdb.util.AbstractTable.ColumnWriterString;
import tsdb.util.AggregationInterval;
import tsdb.util.DataEntry;
import tsdb.util.DataQuality;
import tsdb.util.DataRow;
import tsdb.util.Measurement;
import tsdb.util.Pair;
import tsdb.util.Table;
import tsdb.util.TimeSeriesMask;
import tsdb.util.TimeUtil;
import tsdb.util.TimestampInterval;
import tsdb.util.TsEntry;
import tsdb.util.iterator.TimestampSeries;
import tsdb.util.iterator.TsIterator;

/**
 * Local implementation of RemoteTsDB
 * @author woellauer
 *
 */
public class ServerTsDB implements RemoteTsDB {


	private final TsDB tsdb; //not null

	public ServerTsDB(TsDB tsdb) throws RemoteException { // !!
		throwNull(tsdb);
		this.tsdb = tsdb;
	}

	//----------------------- sensor

	@Override
	public String[] getSensorNamesOfPlotWithVirtual(String plotID) {
		return tsdb.getSensorNamesOfPlotWithVirtual(plotID);
	}

	@Override
	public String[] getSensorNamesOfGeneralStationWithVirtual(String generalStationName) {
		if(generalStationName==null) {
			Logger.warn("generalStationName null");
			return null;
		}		
		GeneralStation generalStation = tsdb.getGeneralStation(generalStationName);
		if(generalStation==null) {
			Logger.warn("generalStation not found");
			return null;
		}

		TreeSet<String> sensorNameSet = new TreeSet<String>();

		for(Station station:generalStation.stationList) {
			sensorNameSet.addAll(Arrays.asList(station.getSensorNames()));
		}

		for(VirtualPlot virtualPlot:generalStation.virtualPlots) {
			sensorNameSet.addAll(Arrays.asList(virtualPlot.getSensorNames()));
		}		

		return tsdb.includeVirtualSensorNames(sensorNameSet.toArray(new String[sensorNameSet.size()])); 
	}

	@Override
	public Sensor[] getSensors() {
		return tsdb.getSensors().toArray(new Sensor[0]);
	}

	@Override
	public Sensor getSensor(String sensorName) {
		return tsdb.getSensor(sensorName);
	}

	@Override
	public String[] getBaseSchema(String[] rawSchema) {
		return tsdb.getBaseSchema(rawSchema);
	}

	@Override
	public String[] cacheStorageGetSensorNames(String streamName) {
		return tsdb.streamCache.getSensorNames(streamName);
	}

	@Override
	public String[] getValidSchema(String plotID, String[] sensorNames) {
		return tsdb.getValidSchema(plotID, sensorNames);
	}

	@Override
	public String[] getValidSchemaWithVirtualSensors(String plotID, String[] sensorNames) {
		return tsdb.getValidSchemaWithVirtualSensors(plotID, sensorNames);
	}

	@Override
	public String[] supplementSchema(String[] schema, String[] availableSchema) {
		return tsdb.supplementSchema(schema, availableSchema);
	}

	// ----------------------------------- region
	@Override
	public Region[] getRegions() {
		Collection<Region> regions = tsdb.getRegions();
		return regions.toArray(new Region[regions.size()]);
	}

	@Override
	public Region getRegionByName(String name) {
		return tsdb.getRegion(name);
	}

	@Override
	public String[] getRegionLongNames() {
		return tsdb.getRegionLongNames().toArray(String[]::new);
	}

	@Override
	public Region getRegionByLongName(String longName) {
		return tsdb.getRegionByLongName(longName);
	}

	@Override
	public Region getRegionByPlot(String plotID) {
		VirtualPlot virtualPlot = tsdb.getVirtualPlot(plotID);
		if(virtualPlot==null) {
			try {
				int index = plotID.indexOf(':');
				if(index>0) {
					String mainPlotID = plotID.substring(0, index);
					virtualPlot = tsdb.getVirtualPlot(mainPlotID);
				}
			} catch (Exception e) {
				Logger.warn(e);
			}
		}
		if(virtualPlot!=null) {
			GeneralStation general = virtualPlot.generalStation;
			if(general!=null) {
				return general.region;
			} else {
				return null;
			}
		}
		Station station = tsdb.getStation(plotID); 
		if(station!=null) {
			GeneralStation general = station.generalStation;
			if(general!=null) {
				return general.region;
			} else {
				return null;
			}
		}
		return null;
	}

	// ---------------------------- general station
	@Override
	public GeneralStationInfo[] getGeneralStations() {
		return tsdb.getGeneralStations().stream().map(g->new GeneralStationInfo(g)).toArray(GeneralStationInfo[]::new);
	}

	@Override
	public GeneralStationInfo[] getGeneralStationsOfRegion(String regionName) {
		return tsdb.getGeneralStationsByRegion(regionName).map(g->new GeneralStationInfo(g)).toArray(GeneralStationInfo[]::new);
	}

	@Override
	public String[] getGeneralStationLongNames(String regionName) {
		return tsdb.getGeneralStationLongNames(regionName);
	}

	// ----------------------------------- plot station virtualPlot
	@Override
	public PlotInfo[] getPlots() {
		return Stream.concat(
				tsdb.getStations().stream().filter(s->s.isPlot).map(s->new PlotInfo(s)), 
				tsdb.getVirtualPlots().stream().map(v->new PlotInfo(v))
				).toArray(PlotInfo[]::new);
	}

	@Override
	public StationInfo[] getStations() {
		return tsdb.getStations().stream().map(s->new StationInfo(s)).toArray(StationInfo[]::new);
	}

	@Override
	public String getStationLoggerTypeName(String stationName) throws RemoteException {
		if(stationName==null) {
			return null;
		}
		Station station = tsdb.getStation(stationName);
		if(station==null) {
			return null;
		}
		if(station.loggerType==null) {
			return null;
		}
		return station.loggerType.typeName;
	}

	@Override
	public String[] getPlotStations(String plotID) {
		VirtualPlot virtualPlot = tsdb.getVirtualPlot(plotID);
		if(virtualPlot==null) {
			return null;
		}
		return virtualPlot.getStationIDs();
	}

	@Override
	public VirtualPlotInfo[] getVirtualPlots() {
		return tsdb.getVirtualPlots().stream().map(v->new VirtualPlotInfo(v)).toArray(VirtualPlotInfo[]::new);
	}

	@Override
	public VirtualPlotInfo getVirtualPlot(String plotID) {
		VirtualPlot virtualPlot = tsdb.getVirtualPlot(plotID);
		if(virtualPlot!=null) {
			return new VirtualPlotInfo(virtualPlot);
		} else {
			return null;
		}
	}

	@Override
	public String[] getStationNames() {
		return tsdb.getStationNames().toArray(new String[0]);
	}

	@Override
	public String[] cacheStorageGetStreamNames() {		
		return tsdb.streamCache.getStationNames().toArray(String[]::new);
	}

	@Override
	public String[] getPlotIDsByGeneralStationByLongName(String longName) {		
		GeneralStation generalStation = tsdb.getGeneralStationByLongName(longName);
		if(generalStation==null) {
			return null;
		}
		ArrayList<String> plotIDList = new ArrayList<String>();
		generalStation.stationList.stream().forEach(station->plotIDList.add(station.stationID));
		generalStation.virtualPlots.stream().forEach(virtualPlot->plotIDList.add(virtualPlot.plotID));
		if(plotIDList.isEmpty()) {
			return null;
		}
		return plotIDList.toArray(new String[0]);
	}

	@Override 
	public ArrayList<TimestampInterval<String>> getPlotTimeSpans() {
		ArrayList<TimestampInterval<String>> result = new ArrayList<TimestampInterval<String>>();

		tsdb.getPlotNames().forEach(plotID->{
			long[] interval = tsdb.getTimeInterval(plotID);
			if(interval!=null) {
				result.add(new TimestampInterval<String>(plotID, interval[0], interval[1]));
			}
		});		

		return result;
	}

	@Override
	public ArrayList<TimestampInterval<String>> getPlotTimeSpansOfGeneralStation(String generalStationName) throws RemoteException {
		System.out.println("*********************************************  getTimeSpanListByGeneralStation   "+generalStationName);
		ArrayList<TimestampInterval<String>> result = new ArrayList<TimestampInterval<String>>();
		GeneralStation generalStation = tsdb.getGeneralStation(generalStationName);
		if(generalStation==null) {
			Logger.warn("generalStationName not found: "+generalStationName);
			return null;
		}
		generalStation.getStationAndVirtualPlotNames().forEach(plotID->{
			long[] interval = tsdb.getTimeInterval(plotID);
			if(interval!=null) {
				result.add(new TimestampInterval<String>(plotID, interval[0], interval[1]));
			}
		});

		return result;
	}

	@Override
	public ArrayList<TimestampInterval<String>> getPlotTimeSpansOfRegion(String regionName) throws RemoteException {
		ArrayList<TimestampInterval<String>> result = new ArrayList<TimestampInterval<String>>();
		tsdb.getGeneralStationsByRegion(regionName).forEach(generalStation->{
			generalStation.getStationAndVirtualPlotNames().forEach(plotID->{
				long[] interval = tsdb.getTimeInterval(plotID);
				if(interval!=null) {
					result.add(new TimestampInterval<String>(plotID, interval[0], interval[1]));
				}
			});	
		});
		return result;
	}

	// ------------------------------- logger

	@Override
	public LoggerType[] getLoggerTypes() {
		return tsdb.getLoggerTypes().toArray(new LoggerType[0]);
	}

	@Override
	public LoggerType getLoggerType(String loggerTypeName) {
		return tsdb.getLoggerType(loggerTypeName);
	}

	// ------------------------------------ source catalog

	@Override
	public SourceEntry[] getSourceCatalogEntries() {
		return tsdb.sourceCatalog.getEntries().toArray(new SourceEntry[0]);
	}

	// ------------------------------------ console

	private final Object command_counter_sync_object = new Object();
	long command_counter=0L;

	Map<Long,Pair<Thread,ConsoleRunner>> commandThreadMap = new ConcurrentHashMap<Long,Pair<Thread,ConsoleRunner>>();

	private long createCommandThreadId() {
		synchronized (command_counter_sync_object) {
			final long commandThreadId = command_counter;
			command_counter++;
			return commandThreadId;
		}
	}

	@Override
	public long execute_console_command(String input_line) throws RemoteException {
		final long commandThreadId = createCommandThreadId();
		ConsoleRunner consolerunner = new ConsoleRunner(tsdb, input_line);
		Thread commandThread = new Thread(consolerunner);		
		commandThread.start();
		System.out.println("execute_console_command: "+input_line+"     "+command_counter);
		commandThreadMap.put(commandThreadId, new Pair<Thread,ConsoleRunner>(commandThread,consolerunner));
		return commandThreadId;
	}

	@Override
	public Pair<Boolean,String[]> console_comand_get_output(long commandThreadId) throws RemoteException {
		Pair<Thread,ConsoleRunner> pair = commandThreadMap.get(commandThreadId);
		if(pair==null) {
			return null;
		}
		System.out.println("console_comand_get_output: "+commandThreadId);
		Thread commandThread = pair.a;
		ConsoleRunner consolerunner = pair.b;
		boolean running = commandThread.isAlive(); //first
		String[] output_lines = consolerunner.getOutputLines();  //and then
		if(!running) {
			commandThreadMap.remove(commandThreadId);
		}

		return new Pair<Boolean,String[]>(running,output_lines);
	}


	//-------------------------------------- query

	@Override
	public TimestampSeries plots_aggregate(String[] plotIDs, String[] columnNames, AggregationInterval aggregationInterval, QualitySettings qualitySettings, boolean interpolated, Long start, Long end) {
		Node node = QueryPlan.plots_aggregate(tsdb, plotIDs, columnNames, aggregationInterval, qualitySettings, interpolated);
		if(node==null) {
			return null;
		}
		TsIterator it = node.get(start, end);
		if(it==null||!it.hasNext()) {
			return null;
		}
		Logger.trace(it.getProcessingChain().getText());
		return it.toTimestampSeries(Arrays.toString(plotIDs));
	}

	@Override
	public TimestampSeries plots_casted(String[] plotIDs, String[] columnNames, AggregationInterval aggregationInterval, QualitySettings qualitySettings, boolean interpolated, Long start, Long end) {
		Node node = QueryPlan.plots_casted(tsdb, plotIDs, columnNames, aggregationInterval, qualitySettings, interpolated);
		if(node==null) {
			return null;
		}
		TsIterator it = node.get(start, end);
		if(it==null||!it.hasNext()) {
			return null;
		}
		Logger.trace(it.getProcessingChain().getText());
		return it.toTimestampSeries(Arrays.toString(plotIDs));
	}

	@Override
	public TimestampSeries plot(String queryType, String plotID, String[] columnNames, AggregationInterval aggregationInterval, QualitySettings qualitySettings, boolean interpolated, Long start, Long end) {
		Node node = null;
		//Logger.info("query " + TimeUtil.oleMinutesToText(start, end));
		if(queryType==null||queryType.equals("standard")) {		
			node = QueryPlan.plot(tsdb, plotID, columnNames, aggregationInterval, qualitySettings, interpolated);
		} else if(queryType.equals("difference")) {
			return null; //TODO remove
			//node = QueryPlan.plotDifference(tsdb, plotID, columnNames, aggregationInterval, dataQuality, interpolated);
		} else {
			Logger.error("queryType unknown");
		}
		if(node==null) {
			return null;
		}
		TsIterator it = node.get(start, end);
		if(it==null||!it.hasNext()) {
			return null;
		}
		//Logger.info(it.getProcessingChain().getText());
		return it.toTimestampSeries(plotID);
	}

	@Override
	public TimestampSeries plotQuartile(String plotID, String[] columnNames, AggregationInterval aggregationInterval, QualitySettings qualitySettings, boolean interpolated, Long start, Long end) {

		Node node = QueryPlan.plot(tsdb, plotID, columnNames, AggregationInterval.HOUR, qualitySettings, interpolated);		
		if(node==null) {
			return null;
		}
		TsIterator hour_it = node.get(start, end);
		if(hour_it==null||!hour_it.hasNext()) {
			return null;
		}

		CollectingAggregator collectingAggregator;
		switch(aggregationInterval) {
		case RAW:
			throw new RuntimeException("no boxplot for "+aggregationInterval);
		case HOUR:
			throw new RuntimeException("no boxplot for "+aggregationInterval);
		case DAY:
			collectingAggregator = new DayCollectingAggregator(tsdb, hour_it);
			break;
		case WEEK:
			collectingAggregator = new WeekCollectingAggregator(new DayCollectingAggregator(tsdb, hour_it));
			break;
		case MONTH:
			collectingAggregator = new MonthCollectingAggregator(new DayCollectingAggregator(tsdb, hour_it));
			break;
		case YEAR:
			collectingAggregator = new YearCollectingAggregator(new MonthCollectingAggregator(new DayCollectingAggregator(tsdb, hour_it)));
			break;
		default:
			throw new RuntimeException("no boxplot for "+aggregationInterval);
		}

		EvaluatingAggregationIterator eai = new EvaluatingAggregationIterator(hour_it.getSchema(),collectingAggregator);

		if(eai==null||!eai.hasNext()) {
			return null;
		}
		Logger.info(eai.getProcessingChain().getText());
		return eai.toTimestampSeries(plotID);
	}	

	@Override
	public TimestampSeries cache(String streamName, String[] columnNames, AggregationInterval aggregationInterval) {
		throw new RuntimeException("not implemted");
		/*Node node =  QueryPlan.cache(tsdb, streamName, columnNames, aggregationInterval);
		if(node==null) {
			return null;
		}
		TsIterator it = node.get(null, null);
		if(it==null||!it.hasNext()) {
			return null;
		}
		return it.toTimestampSeries(streamName);*/		
	}

	@Override
	public TimeSeriesMask getTimeSeriesMask(String stationName, String sensorName) {
		return tsdb.streamStorage.getTimeSeriesMask(stationName, sensorName);
	}

	@Override
	public TimeSeriesMask getTimeSeriesSuspectMask(String stationName, String sensorName) {
		return tsdb.streamStorage.getTimeSeriesSuspectMask(stationName, sensorName);
	}

	@Override
	public void setTimeSeriesMask(String stationName, String sensorName, TimeSeriesMask timeSeriesMask) {
		tsdb.streamStorage.setTimeSeriesMask(stationName, sensorName, timeSeriesMask, true);
	}

	@Override
	public void addTimeSeriesMaskInterval(String station, String sensor, String start, String end, String user, String date, String comment, MaskType maskType) throws RemoteException {
		String csvPath = tsdb.configDirectory + "/" + maskType.csvFiename;

		int timestampStart = TimeUtil.parseStartTimestamp(start);
		int timestampEnd = TimeUtil.parseEndTimestamp(end);		

		File csvFile = new File(csvPath);
		boolean fileExists = csvFile.exists();

		try (CSVWriter writer = new CSVWriter(new FileWriter(csvFile, true))) {
			if (!fileExists) {
				String[] header = {"station", "sensor", "start", "end", "user", "date", "comment" };
				writer.writeNext(header);
			}

			String[] row = {
					station,
					sensor,
					start,
					end,
					user,
					date,
					comment	            
			};
			writer.writeNext(row);

			LoadMasks.insertMask(tsdb, csvFile.toString(), row, station, sensor, timestampStart, timestampEnd, maskType, true);

			Logger.info("Mask entry added: station={}, sensor={}, start={}, end={}", station, sensor, start, end);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	@Override
	public ArrayList<MaskListEntry> getTimeSeriesMaskList(String stationName, String sensorName, MaskType maskType) throws RemoteException {
		ArrayList<MaskListEntry> result = new ArrayList<MaskListEntry>();
		
		collectRegionTimeSeriesMaskLists(stationName, sensorName, maskType, result);
		
		String csvPath = tsdb.configDirectory + "/" + maskType.csvFiename;
		collectTimeSeriesMaskList(stationName, sensorName, maskType, true, csvPath, result);
		
		return result;
	}
	
	private void collectRegionTimeSeriesMaskLists(String stationName, String sensorName, MaskType maskType, ArrayList<MaskListEntry> result) throws RemoteException {
		try {
			ConfigLoader configLoader = new ConfigLoader(tsdb);
			for(Path path : Files.newDirectoryStream(Paths.get(tsdb.configDirectory), path->path.toFile().isDirectory())) {
				String dir = path.toString();
				try {
					if(configLoader.isRegion(dir + "/region.ini", TsDBFactory.JUST_ONE_REGION)) {						
						String csvPath = dir + "/" + maskType.csvFiename;						
						collectTimeSeriesMaskList(stationName, sensorName, maskType, false, csvPath, result);
					}
				} catch(Exception e) {
					Logger.info("could not load meta data of  "+path+"  "+e);
				}
			}
		} catch(Exception e) {
			Logger.error(e);
		}
	}
	
	
	private void collectTimeSeriesMaskList(String stationName, String sensorName, MaskType maskType, boolean withLineNumber, String csvPath, ArrayList<MaskListEntry> result) throws RemoteException {
		File csvFile = new File(csvPath);
		if(csvFile.exists()) {
			Logger.info("load mask " + maskType + " from " + csvFile);
			Table maskTable = Table.readCSV(csvFile, ',');

			ColumnReaderString colStation = maskTable.createColumnReader("station");
			ColumnReaderString colSensor = maskTable.createColumnReader("sensor");
			ColumnReaderString colStart = maskTable.createColumnReader("start");
			ColumnReaderString colEnd = maskTable.createColumnReader("end");
			ColumnReaderString colUser = maskTable.createSafeColumnReader("user", "");
			ColumnReaderString colDate = maskTable.createSafeColumnReader("date", "");
			ColumnReaderString colComment = maskTable.createSafeColumnReader("comment", "");
			ColumnReaderString colRemoved = maskTable.createSafeColumnReader("removed", "");

			for(int rowIndex0 = 0; rowIndex0 < maskTable.rows.length; rowIndex0++) {
				String[] row = maskTable.rows[rowIndex0];
				if(Table.isNoComment(row) && row.length > 1) {
					try {
						String station = colStation.get(row);
						if(stationName.equals(station)) {
							String sensor = colSensor.get(row);
							if("*".equals(sensor) || sensorName.equals(sensor)) {
								String start = colStart.get(row);
								String end = colEnd.get(row);
								String user = colUser.get(row);
								String date = colDate.get(row);
								String comment = colComment.get(row);
								String removed = colRemoved.get(row);
								int lineNumber = withLineNumber ? (rowIndex0 + 2) : -1;

								result.add(new MaskListEntry(maskType, lineNumber, stationName, sensorName, start, end, user, date, comment, removed));
							}
						}
					} catch(Exception e) {
						Logger.error(e + "   line " + (rowIndex0 + 2) + " in " + Arrays.toString(row));
					}
				}
			}
		}
	}
	
	
	@Override
	public void addTimeSeriesMaskListEntry(MaskListEntry entry) throws RemoteException {
		String csvPath = tsdb.configDirectory + "/" + entry.type.csvFiename;
		File csvFile = new File(csvPath);
		Logger.info("load mask " + entry.type + " from " + csvFile);
		Table maskTable =  csvFile.exists() ? Table.readCSV(csvFile, ',') : Table.createEmpty();

		ColumnWriterString colStation = maskTable.createColumnWriter("station", true);
		ColumnWriterString colSensor = maskTable.createColumnWriter("sensor", true);
		ColumnWriterString colStart = maskTable.createColumnWriter("start", true);
		ColumnWriterString colEnd = maskTable.createColumnWriter("end", true);
		ColumnWriterString colUser = maskTable.createExpandingColumnWriter("user", true);
		ColumnWriterString colDate = maskTable.createExpandingColumnWriter("date", true);
		ColumnWriterString colComment = maskTable.createExpandingColumnWriter("comment", true);
		ColumnWriterString colRemoved = maskTable.createExpandingColumnWriter("removed", true);
		
		String[] row = maskTable.newEmptyRow();
	    colStation.equalsValue(row, entry.station);
	    colSensor.set(row, entry.sensor);
	    colStart.set(row, entry.start);
	    colEnd.set(row, entry.end);
	    colUser.set(row, entry.user);
	    colDate.set(row, entry.date);
	    colComment.set(row, entry.comment);
	    colRemoved.set(row, entry.removed);

	    maskTable.addRow(row);
	    maskTable.writeCSV(csvFile, ',');
	}

	
	@Override
	public void setTimeSeriesMaskListEntry(MaskListEntry entry) throws RemoteException {
		String csvPath = tsdb.configDirectory + "/" + entry.type.csvFiename;
		File csvFile = new File(csvPath);
		
	    if(!csvFile.exists()) {
	        Logger.error("Mask file does not exist: " + csvFile);
	        throw new RuntimeException("Mask file does not exist: " + csvPath);
	    }
	    
	    Logger.info("update mask " + entry.type + " from " + csvFile + "   " + entry);
	    Table maskTable = Table.readCSV(csvFile, ',');
	    
	    if(entry.line < 2 || entry.line > maskTable.rows.length + 1) {
	        Logger.error("Invalid line number: " + entry.line + " (valid range: 2-" + (maskTable.rows.length + 1) + ")");
	        throw new RuntimeException("Invalid line number: " + entry.line);
	    }

		ColumnWriterString colStation = maskTable.createColumnWriter("station", true);
		ColumnWriterString colSensor = maskTable.createColumnWriter("sensor", true);
		ColumnWriterString colStart = maskTable.createColumnWriter("start", true);
		ColumnWriterString colEnd = maskTable.createColumnWriter("end", true);
		ColumnWriterString colUser = maskTable.createExpandingColumnWriter("user", true);
		ColumnWriterString colDate = maskTable.createExpandingColumnWriter("date", true);
		ColumnWriterString colComment = maskTable.createExpandingColumnWriter("comment", true);
		ColumnWriterString colRemoved = maskTable.createExpandingColumnWriter("removed", true);
		
	    int rowIndex = entry.line - 2;
		String[] row = maskTable.rows[rowIndex];	    
		row = colStation.set(row, entry.station);
		row = colSensor.set(row, entry.sensor);
		row = colStart.set(row, entry.start);
		row = colEnd.set(row, entry.end);
		row = colUser.set(row, entry.user);
		row = colDate.set(row, entry.date);
		row = colComment.set(row, entry.comment);
		row = colRemoved.set(row, entry.removed);
		maskTable.rows[rowIndex] = row;

	    maskTable.writeCSV(csvFile, ',');
	    
	    new ClearMasks(tsdb).run();
	    new LoadMasks(tsdb).run();
	}
	// ----- monitoring -------

	@Override
	public ArrayList<PlotStatus> getPlotStatus(String plotName, boolean withPlotMessage) {
		return collectPlotStatuses(Stream.of(plotName), withPlotMessage);
	}

	@Override
	public ArrayList<PlotStatus> getPlotStatuses(boolean withPlotMessage) {
		return collectPlotStatuses(tsdb.getPlotNames(), withPlotMessage);
	}

	@Override
	public ArrayList<PlotStatus> getPlotStatusesOfGeneralStation(String generalStationName, boolean withPlotMessage) {		
		GeneralStation generalStation = tsdb.getGeneralStation(generalStationName);
		if(generalStation==null) {
			Logger.warn("generalStationName not found: "+generalStationName);
			return null;
		}		
		return collectPlotStatuses(generalStation.getStationAndVirtualPlotNames(), withPlotMessage);
	}

	@Override
	public ArrayList<PlotStatus> getPlotStatusesOfRegion(String regionName, boolean withPlotMessage) {
		return collectPlotStatuses(tsdb.getGeneralStationsByRegion(regionName).flatMap(g->g.getStationAndVirtualPlotNames()), withPlotMessage);
	}

	private ArrayList<PlotStatus> collectPlotStatuses(Stream<String> plotIDstream, boolean withPlotMessage) {
		return collectPlotStatuses(plotIDstream, new ArrayList<PlotStatus>(), withPlotMessage);
	}

	private ArrayList<PlotStatus> collectPlotStatuses(Stream<String> plotIDstream, ArrayList<PlotStatus> result, boolean withPlotMessage) {
		Map<String, PlotMessage> m = null;
		if(withPlotMessage) {
			try {
				ParseReceiverLogFile prlf = new ParseReceiverLogFile();
				prlf.insertDirectory(TsDBFactory.WEBFILES_PATH+"/supplement/log");
				m = prlf.plotMap;
			} catch(Exception e) {
				Logger.error(e);
			}
		}
		Map<String, PlotMessage> messageMap = m;

		plotIDstream.forEach(plotID->{
			long[] interval = tsdb.getStatusTimeInterval(plotID);
			if(interval != null) {
				float voltage = Float.NaN;
				float voltage_min_watch = 0;
				float voltage_min_good = 0;
				float voltage_min_error = Float.MAX_VALUE;
				float scale = 1;
				StreamIterator it = null;
				//tsdb.streamStorage.getStationTimeInterval(plotID);
				{
					scale = 1;
					String sensorName = "UOtt";
					voltage_min_watch = 11.8f;
					voltage_min_good = 12.2f;
					voltage_min_error = 15.0f;
					int[] sensorInterval = tsdb.streamStorage.getSensorTimeInterval(plotID, sensorName);
					if(sensorInterval != null && sensorInterval[1] + (60*24) >= interval[1]) {
						it = tsdb.streamStorage.getRawSensorIterator(plotID, sensorName, (long)sensorInterval[1], (long)sensorInterval[1]);
					}
				}
				if(it == null) {
					scale = 1;
					String sensorName = "UB";
					voltage_min_watch = 11.8f;
					voltage_min_good = 12.2f;
					voltage_min_error = 15.0f;
					int[] sensorInterval = tsdb.streamStorage.getSensorTimeInterval(plotID, sensorName);
					if(sensorInterval!=null&&sensorInterval[1] + (60*24) >= interval[1]) {
						it = tsdb.streamStorage.getRawSensorIterator(plotID, sensorName, (long)sensorInterval[1], (long)sensorInterval[1]);
					}
				}
				if(it != null) {
					if(it.hasNext()) {
						DataEntry e = it.next();
						//if(e.timestamp==ub[1]) {
						voltage = e.value;
						//} else {
						//	Logger.warn("timestamp error");
						//}
					}
				} else {
					Node node = null;
					{
						scale = 1000;
						String sensorName = "tt_battery_voltage";
						/*voltage_min_watch = 3.2f;
						voltage_min_good = 3.4f;
						voltage_min_error = 5.0f;*/
						voltage_min_watch = 3.5f;
						voltage_min_good = 3.7f;
						voltage_min_error = 5.0f;
						String[] schema = new String[] {sensorName};
						if(tsdb.isValidSchemaWithVirtualSensors(plotID, schema)) {
							schema = tsdb.supplementSchema(plotID, schema);
							//Logger.info("status get: " + Arrays.toString(schema));
							node = QueryPlan.plot(tsdb, plotID, schema, AggregationInterval.RAW, QualitySettings.ofDataQuality(DataQuality.Na), false);
						}
					}
					if(node == null ){
						scale = 1000;
						String sensorName = "tt_Battery_level";
						/*voltage_min_watch = 3.4f;
						voltage_min_good = 3.5f;
						voltage_min_error = 5.0f;*/
						voltage_min_watch = 3.6f;
						voltage_min_good = 3.8f;
						voltage_min_error = 5.0f;
						String[] schema = new String[] {sensorName};
						if(tsdb.isValidSchemaWithVirtualSensors(plotID, schema)) {
							schema = tsdb.supplementSchema(schema, getSensorNamesOfPlotWithVirtual(plotID));
							//Logger.info("status get: " + Arrays.toString(schema));
							node = QueryPlan.plot(tsdb, plotID, schema, AggregationInterval.RAW, QualitySettings.ofDataQuality(DataQuality.Na), false);
						}
					}
					if(node != null ) {
						long[] sensorInterval = node.getTimeInterval();
						if(sensorInterval != null && sensorInterval[1] + (60*24) >= interval[1]) {
							TsIterator tsIt = node.get(sensorInterval[1], sensorInterval[1]);
							if(tsIt != null && tsIt.hasNext()) {
								TsEntry e = tsIt.next();
								voltage = e.data[0];
							}							
						}
					}
				}

				PlotMessage plotMessage = null;
				try {
					if(messageMap != null) {
						plotMessage = messageMap.get(plotID);
					}
				} catch(Exception e) {
					Logger.error(e);
				}
				result.add(new PlotStatus(plotID, (int)interval[0], (int)interval[1], voltage / scale, voltage_min_watch, voltage_min_good, voltage_min_error, plotMessage));
			}
		});		
		return result;
	}

	// ----- monitoring -------

	@Override
	public ArrayList<Measurement> getMonitoring(String[] plotIDs, String[] sensorNames) throws RemoteException {
		ArrayList<Measurement> result = new ArrayList<Measurement>();
		if(plotIDs != null) {
			for(String plotID : plotIDs) {
				DataEntry[] dataEntries = new DataEntry[sensorNames.length];			
				for (int i = 0; i < sensorNames.length; i++) {
					/*DataEntry dataEntry = DataEntry.NA;
				int[] sensorInterval = tsdb.streamStorage.getSensorTimeInterval(plotID, sensorNames[i]);
				if(sensorInterval != null) {
					StreamIterator it = tsdb.streamStorage.getRawSensorIterator(plotID, sensorNames[i], (long)sensorInterval[1], (long)sensorInterval[1]);
					if(it != null && it.hasNext()) {
						dataEntry = it.next();						
					}
				}
				dataEntries[i] = dataEntry;*/
					DataEntry dataEntry = DataEntry.NA;
					String sensorName = sensorNames[i];
					String[] supplementedSchema = tsdb.supplementSchema(new String[] {sensorName}, tsdb.getSensorNamesOfPlotWithVirtual(plotID));			
					String[] validSchema =  tsdb.getValidSchemaWithVirtualSensors(plotID, supplementedSchema);
					if(validSchema.length > 0) {
						//Logger.info(plotID + "   " + sensorName + " --> " + Arrays.toString(validSchema));
						Node node = QueryPlan.plot(tsdb, plotID, validSchema, AggregationInterval.RAW, QualitySettings.ofDataQuality(DataQuality.Na), false);
						if(node != null) {	
							//Logger.info("node " + node);
							//int[] timeInterval = node.getSensorTimeInterval(sensorName);
							int[] timeInterval = getSensorTimeInterval(sensorName, node);
							if(timeInterval != null) {
								//Logger.info("interval " + TimeUtil.oleMinutesToText(timeInterval[0]) + " - " + TimeUtil.oleMinutesToText(timeInterval[1]));
								TsIterator it = node.get((long) timeInterval[1], (long) timeInterval[1]);
								if(it != null && it.hasNext()) {
									TsEntry tsEntry = it.next();
									dataEntry = new DataEntry((int) tsEntry.timestamp, tsEntry.data[0]);
								}						
							}
							/*long[] timeInterval = node.getTimestampInterval();
						TsIterator it = node.get(timeInterval[1], timeInterval[1]);
						if(it != null && it.hasNext()) {
							TsEntry tsEntry = it.next();
							dataEntry = new DataEntry((int) tsEntry.timestamp, tsEntry.data[0]);
						}*/
						}
					}
					dataEntries[i] = dataEntry;
				}
				Measurement measurement = new Measurement(plotID, dataEntries);
				result.add(measurement);
			}		
		}
		return result;
	}

	private int[] getSensorTimeInterval(String sensorName, Node node) {
		HashSet<String> sensorNames = tsdb.getSensorDependencySources(sensorName);
		int[] timeInterval = null;
		for(String s : sensorNames) {
			int[] i = node.getSensorTimeInterval(s);
			if(i == null) {
				return null;
			}
			if(timeInterval == null) {
				timeInterval = i;
			} else {
				if(i[0] > timeInterval[1] || i[1] < timeInterval[0]) {
					return null;
				}
				if(i[0] > timeInterval[0]) {
					timeInterval[0] = i[0];
				}
				if(i[1] < timeInterval[1]) {
					timeInterval[1] = i[1];
				}
			}
		}
		return timeInterval;
	}

	// ----- info -------

	@Override
	public String get_tubedb_version() throws RemoteException {
		// TODO Auto-generated method stub
		return TsDB.tubedb_version;
	}

	// ---- IoT API support -----

	@Override
	public void clearData() throws RemoteException {
		tsdb.clear();		
	}

	@Override
	public void insertOneValue(String stationName, String sensorName, int timestamp, float value) throws RemoteException {
		DataEntry[] dataEntries = new DataEntry[] {new DataEntry(timestamp, value)};
		tsdb.streamStorage.insertDataEntryArray(stationName, sensorName, dataEntries);
		tsdb.streamStorage.commit();		
	}

	@Override
	public String[] getInternalStoredStreamNames() throws RemoteException {
		return tsdb.streamStorage.getStationNames().toArray(new String[0]);
	}

	@Override
	public String[] getInternalStoredSensorNames(String streamName) throws RemoteException {
		return tsdb.streamStorage.getSensorNames(streamName);
	}

	public DataEntry[] readRawData(String stationName, String sensorName) throws RemoteException {
		StreamIterator it = tsdb.streamStorage.getRawSensorIterator(stationName, sensorName, null, null);
		if(it == null || !it.hasNext()) {
			return null;
		}
		return it.remainingToArray();
	}

	@Override
	public TimestampSeries readRawData(String stationName, String[] sensorNames) throws RemoteException {
		TsIterator it = tsdb.streamStorage.getRawIterator(stationName, sensorNames, null, null);
		if(it == null || !it.hasNext()) {
			return null;
		}
		return it.toTimestampSeries(stationName);
	}

	// ---- insert support -----

	@Override
	public void insertDataRows(String stationName, String[] sensorNames, Collection<DataRow> dataRows) throws RemoteException {
		tsdb.streamStorage.insertDataRows(stationName, sensorNames, dataRows);
		tsdb.streamStorage.commit();

	}

	@Override
	public void insertSourceCatalogEntry(SourceEntry sourceEntry) throws RemoteException {
		tsdb.sourceCatalog.insert(sourceEntry);
		tsdb.sourceCatalog.commit();
	}

	@Override
	public int[] getInternalStoredSensorTimeRange(String streamName) throws RemoteException {
		int[] interval = tsdb.streamStorage.getStationTimeInterval(streamName, Integer.MIN_VALUE, Integer.MAX_VALUE);
		return interval;
	}

	@Override
	public int[] cacheStorageGetSensorTimeRange(String streamName) {
		int[] interval = tsdb.streamCache.getStationTimeInterval(streamName, Integer.MIN_VALUE, Integer.MAX_VALUE);
		return interval;
	}
}
